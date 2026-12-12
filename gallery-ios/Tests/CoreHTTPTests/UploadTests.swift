@testable import CoreHTTP
import CoreAPI
import CoreModel
import Foundation
import Network
import Testing

/// Bodies that are sent as they are read (spec 4.5), through the gate of `ServerConnection`.
@Suite(.timeLimit(.minutes(2)))
struct UploadTests {
  private static let path = "/api/assets"

  private func send(
    _ rig: ConnectionRig, _ session: Session, _ body: UploadBody, onAnyNetwork: Bool = true,
    onSent: @escaping @Sendable (Int64) -> Void = { _ in }
  ) async throws -> Answer {
    try await rig.connection.upload(
      session, ["assets"], headers: [("x-immich-checksum", "ab")], body, onAnyNetwork: onAnyNetwork, onSent: onSent
    )
  }

  /// Writes from a thread of its own, as a photo library does. Says how it ended.
  private func feed(_ body: UploadBody, _ pieces: [Data], finish: Bool = true) -> Later<String> {
    let done = Later<String>()
    Thread.detachNewThread {
      do {
        for piece in pieces { try body.write(piece) }
        if finish { try body.finish() }
        done.finish(.success("written"))
      } catch {
        done.finish(.success("over"))
      }
    }
    return done
  }

  private func pieces(_ count: Int, _ size: Int) -> [Data] { (0..<count).map { Data(repeating: UInt8($0 % 251), count: size) } }

  private func failure(_ work: () async throws -> some Any) async -> UploadFailure? {
    do {
      _ = try await work()
      return nil
    } catch {
      return error as? UploadFailure
    }
  }

  @Test func theBodyArrivesWholeWithItsLengthAndEverythingTheSessionCarries() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    rig.server.set(Self.path, .json(#"{"id":"x"}"#, 201))
    let all = pieces(40, 100_000), body = UploadBody(length: 4_000_000), sent = Shared<[Int64]>([])
    let fed = feed(body, all)
    let answer = try await send(rig, session, body) { bytes in sent.change { $0.append(bytes) } }
    #expect(answer.code == 201 && answer.text("id") == "x")
    let got = try #require(rig.server.sent(Self.path).first)
    #expect(got.body == all.reduce(Data(), +))
    #expect(got["Content-Length"] == "4000000" && got["Transfer-Encoding"] == nil)
    #expect(got["x-immich-checksum"] == "ab" && got["x-gallery-app"] == "1" && got.cookie.contains("immich_access_token=a-token"))
    #expect(try await fed.value() == "written")
    #expect(sent.value == sent.value.sorted() && sent.value.last == 4_000_000)
  }

  @Test func manySmallPiecesArriveInTheirOrder() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    rig.server.set(Self.path, .json("{}", 201))
    var dice = SystemRandomNumberGenerator()
    var all: [Data] = []
    while all.reduce(0, { $0 + $1.count }) < 300_000 {
      all.append(Data((0..<Int.random(in: 1...700, using: &dice)).map { _ in UInt8.random(in: 0...255) }))
    }
    let whole = all.reduce(Data(), +), body = UploadBody(length: Int64(whole.count))
    let fed = feed(body, all)
    _ = try await send(rig, session, body)
    #expect(try await fed.value() == "written")
    #expect(rig.server.sent(Self.path).first?.body == whole)
  }

  @Test func manyUploadsOfAllSizesArriveAndNoneHangs() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    rig.server.set(Self.path, .json("{}", 201))
    for n in 0..<150 {
      rig.server.forget()
      let size = [0, 1, 65_535, 65_536, 65_537, 1 << 20, (1 << 20) + 1, 2_500_000][n % 8] + n,
        piece = [1 << 20, 4_096, 65_536, 300_000][n % 4]
      let body = UploadBody(length: Int64(size))
      let fed = feed(body, stride(from: 0, to: size, by: piece).map { Data(count: min(piece, size - $0)) })
      let sending = Task { try await send(rig, session, body) }
      let late = Task {
        try await Task.sleep(for: .seconds(30))
        sending.cancel()
      }
      _ = try await sending.value
      late.cancel()
      #expect(try await fed.value() == "written")
      #expect(rig.server.sent(Self.path).first?.body.count == size, "\(size) in \(piece)")
    }
  }

  @Test func whoeverReadsWaitsForTheConnection() async throws {
    let body = UploadBody(length: 10_000_000)
    let fed = feed(body, pieces(100, 100_000))
    await aMoment()
    #expect(!fed.isFinished, "nobody takes anything")
    body.end()
    #expect(try await fed.value() == "over")
    #expect(throws: UploadBody.Over.self) { try body.write(Data([1])) }
  }

  @Test func aBodyThatIsNotFinishedIsNoRequest() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    rig.server.set(Self.path, .json("{}", 201))
    let body = UploadBody(length: 1_000_000)
    _ = feed(body, pieces(5, 100_000), finish: false)
    let sending = Task { try await send(rig, session, body) }
    await eventually("half of it is out") { body.taken == 500_000 }
    sending.cancel()
    await #expect(throws: CancellationError.self) { try await sending.value }
    await aMoment()
    #expect(rig.server.sent(Self.path).isEmpty)
    #expect(body.taken == 500_000)
  }

  @Test func aBodyOfAnotherLengthThanItSaidIsNoRequestEither() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    rig.server.set(Self.path, .json("{}", 201))
    let body = UploadBody(length: 1_000_000)
    let sending = Task { try await send(rig, session, body) }
    try body.write(Data(count: 999_999))
    #expect(throws: UploadBody.WrongLength.self) { try body.finish() }
    #expect(throws: UploadBody.WrongLength.self) { try body.write(Data(count: 2)) }
    await eventually("out") { body.taken == 999_999 }
    sending.cancel()
    await #expect(throws: CancellationError.self) { try await sending.value }
    await aMoment()
    #expect(rig.server.sent(Self.path).isEmpty)
  }

  @Test func aConnectionThatBreaksIsNotTriedAgainByItself() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    rig.server.set(Self.path, Reply(hangsUp: true))
    let body = UploadBody(length: 1_000_000)
    _ = feed(body, pieces(10, 100_000))
    let failure = await failure { try await send(rig, session, body) }
    #expect(failure?.extent == .unknown && kind(failure?.error) == "unreachable")
    await aMoment()
    #expect(rig.server.sent(Self.path).count == 1)
  }

  /// A connection that was kept and that the server has closed meanwhile.
  @Test func aDeadConnectionDoesNotSendItTwice() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    rig.server.set(Self.path, .json("{}", 201).with("Connection", "close"))
    for _ in 0..<5 {
      let body = UploadBody(length: 10)
      _ = feed(body, pieces(1, 10))
      _ = await failure { try await send(rig, session, body) }
    }
    #expect(rig.server.sent(Self.path).allSatisfy { $0.body.count == 10 })
    #expect(rig.server.sent(Self.path).count <= 5)
  }

  @Test func anAnswerBeforeTheBodyWasReadCountsAndEndsTheReading() async throws {
    let rig = try await ConnectionRig()
    let raw = try await RawServer { connection, request in
      if request.hasPrefix("GET /api/users/me") {
        _ = await connection.write(
          Data(
            "HTTP/1.1 200 X\r\nContent-Type: application/json\r\nContent-Length: 45\r\n\r\n{\"id\":\"\(RemoteId.number(1))\"}\n"
              .utf8))
        return
      }
      _ = await connection.write(
        Data("HTTP/1.1 200 X\r\nContent-Type: application/json\r\nContent-Length: 10\r\n\r\n{\"id\":\"x\"}".utf8))
      while await connection.read() != nil {}
    }
    let session = try await rig.signIn(nil, raw.endpoint)
    let body = UploadBody(length: 500_000_000)
    let fed = feed(body, pieces(5000, 100_000))
    let answer = try await send(rig, session, body)
    #expect(answer.code == 200 && answer.text("id") == "x")
    #expect(try await fed.value() == "over")
    #expect(body.taken < 500_000_000)
  }

  /// A proxy that refuses the size by what was announced, and hangs up.
  @Test(arguments: [false, true])
  func aRefusalBeforeTheBodyWasReadIsHeard(_ drains: Bool) async throws {
    let rig = try await ConnectionRig()
    let raw = try await RawServer { connection, request in
      if request.hasPrefix("GET /api/users/me") {
        _ = await connection.write(
          Data(
            "HTTP/1.1 200 X\r\nContent-Type: application/json\r\nContent-Length: 45\r\n\r\n{\"id\":\"\(RemoteId.number(1))\"}\n"
              .utf8))
        return
      }
      _ = await connection.write(
        Data("HTTP/1.1 413 X\r\nContent-Type: text/html\r\nConnection: close\r\nContent-Length: 4\r\n\r\nbig!".utf8))
      if drains { while await connection.read() != nil {} }
    }
    let session = try await rig.signIn(nil, raw.endpoint)
    let body = UploadBody(length: 500_000_000)
    let fed = feed(body, pieces(5000, 100_000))
    if drains {
      #expect(try await send(rig, session, body).code == 413)
    } else {
      // Closing with bytes unread makes the system reset the connection, and a reset may destroy the answer before it is read:
      // then nothing was heard, and that is what is said. Real proxies linger for this reason; the other case is one of them.
      do {
        #expect(try await send(rig, session, body).code == 413)
      } catch let failure as UploadFailure {
        guard case .unreachable = failure.error else { Issue.record("\(failure)"); return }
      }
    }
    #expect(try await fed.value() == "over")
  }

  /// Over plain http the network in use decides too, and never more than was allowed.
  @Test(arguments: [false, true])
  func whatMustNotGoOverANetworkThatCostsIsKeptFromIt(_ onAnyNetwork: Bool) async throws {
    let rig = try await ConnectionRig()
    var request = URLRequest(url: try #require(URL(string: "http://10.0.0.1/api/assets")))
    Wire.restrict(&request, onAnyNetwork: onAnyNetwork)
    #expect(request.allowsCellularAccess == onAnyNetwork && request.allowsExpensiveNetworkAccess == onAnyNetwork)
    #expect(request.allowsConstrainedNetworkAccess == onAnyNetwork)
    for url in ["http://10.0.0.1/api", "https://gallery.test/api"] {
      let endpoint = try #require(ServerURL(url))
      let outgoing = Outgoing(url: endpoint, scope: RequestScope(server: endpoint))
      let sent = rig.wire.confined(request, outgoing, to: .unknown)
      #expect(sent.allowsCellularAccess == onAnyNetwork && sent.allowsExpensiveNetworkAccess == onAnyNetwork)
      #expect(sent.allowsConstrainedNetworkAccess == onAnyNetwork)
    }
  }

  /// immich-32550.
  @Test func theLogNamesNoAddressAndNoSecretWhateverFails() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    for reply in [Reply(hangsUp: true), .json(#"{"message":"x"}"#, 500), .page(), .json("{}", 201)] {
      rig.server.set(Self.path, reply)
      let body = UploadBody(length: 10)
      _ = feed(body, pieces(1, 10))
      _ = await failure { try await send(rig, session, body) }
    }
    let lines = await rig.log.read(limit: 1000).joined(separator: "\n")
    #expect(
      lines.contains("/assets") && !lines.contains("\(rig.server.port)") && !lines.contains("127.0.0.1")
        && !lines.contains("a-token"), "\(lines)")
  }

  @Test func withoutASessionNothingGoesOut() async throws {
    let rig = try await ConnectionRig()
    let old = try await rig.signIn()
    try await rig.signIn()
    let body = UploadBody(length: 10)
    _ = feed(body, pieces(1, 10))
    let failure = await failure { try await send(rig, old, body) }
    #expect(failure?.extent == .nothing && kind(failure?.error) == "unauthorized")
    #expect(rig.server.sent(Self.path).isEmpty && body.taken == 0)
  }

  @Test func aSessionThatEndsTakesItsUploadsWithIt() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    rig.server.set(Self.path, .json("{}", 201))
    let body = UploadBody(length: 1_000_000)
    _ = feed(body, pieces(5, 100_000), finish: false)
    let sending = Task { await failure { try await send(rig, session, body) } }
    await eventually("under way") { body.taken == 500_000 }
    try await rig.sessions.signOut()
    #expect(kind(await sending.value?.error) == "unauthorized")
    #expect(rig.server.sent(Self.path).isEmpty)
  }

  @Test func onAnotherNetworkNothingGoesOnOverPlainHTTP() async throws {
    let rig = try await ConnectionRig()
    let endpoint = rig.server.at("gallery.test")
    let session = try await rig.signIn(nil, endpoint)
    rig.server.set(Self.path, .json("{}", 201))
    let body = UploadBody(length: 1_000_000)
    _ = feed(body, pieces(5, 100_000), finish: false)
    let sending = Task { await failure { try await send(rig, session, body) } }
    await eventually("under way") { body.taken == 500_000 }
    rig.network.moveTo("other")
    #expect(await sending.value?.extent == .unknown)
    #expect(rig.server.sent(Self.path).isEmpty)
  }

  @Test func aRedirectIsAnAnswerAndAPageIsNone() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    rig.server.set(Self.path, .redirect(rig.other.at("localhost", Self.path).text, 307))
    var body = UploadBody(length: 10)
    _ = feed(body, pieces(1, 10))
    #expect(try await send(rig, session, body).code == 307)
    #expect(rig.other.requests.isEmpty)
    rig.server.set(Self.path, .page())
    body = UploadBody(length: 10)
    _ = feed(body, pieces(1, 10))
    #expect(await failure { try await send(rig, session, body) }?.extent == .unknown)
  }

  @Test func anAnswerWithoutAnEndIsCutOff() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    rig.server.set(
      Self.path, Reply(headers: [("Content-Type", "application/json")], body: Data(repeating: 0x20, count: 2_000_000)))
    let body = UploadBody(length: 10)
    _ = feed(body, pieces(1, 10))
    #expect(await failure { try await send(rig, session, body) }?.extent == .unknown)
  }

  @Test func aRefusedTokenIsAnAnswerAndEndsTheSessionOnceTheServerConfirms() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    rig.endNow()
    rig.server.set(Self.path, .json(#"{"message":"Invalid user token"}"#, 401))
    let body = UploadBody(length: 10)
    _ = feed(body, pieces(1, 10))
    _ = await failure { try await send(rig, session, body) }
    await eventually("expired") { rig.sessions.state.value == .expired(rig.alice) }
  }

  /// Reachability's times a quarter of the app's: a silent probe is over in 0.75 s.
  @Test func aSilentProbeProvesNothingMeanwhile() async throws {
    let rig = try await ConnectionRig(timers: SoonerTimers(0.25))
    let session = try await rig.signIn()
    _ = await rig.get()
    rig.server.set(Self.path, .json("{}", 201))
    let body = UploadBody(length: 1_000_000)
    _ = feed(body, pieces(5, 100_000), finish: false)
    let sending = Task { await failure { try await send(rig, session, body) } }
    await eventually("under way") { body.taken == 500_000 }
    rig.server.set("/api/server/ping", .silent)
    #expect(await rig.connection.check())
    sending.cancel()
    _ = await sending.value
    #expect(!(await rig.connection.check()))
  }
}
