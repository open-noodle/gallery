@testable import CoreHTTP
import CoreAPI
import CoreModel
import Foundation
import Security
import Testing

/// Videos: parts of them, from the server or from where it keeps them, and nothing of the session but to the server.
@Suite(.timeLimit(.minutes(1)))
struct MediaStreamTests {
  private static let file = Data((0..<5000).map { UInt8($0 % 251) })

  /// As the server and S3 answer.
  private static func ranged(_ request: Received) -> Reply {
    guard let range = request["Range"]?.dropFirst(6).split(separator: "-", omittingEmptySubsequences: false), let start = Int(range[0]) else {
      return Reply(headers: [("Content-Type", "video/mp4")], body: file)
    }
    guard start < file.count else { return Reply(code: 416, headers: [("Content-Range", "bytes */\(file.count)")]) }
    let end = min(Int(range[1]) ?? .max, file.count - 1)
    return Reply(
      code: 206, headers: [("Content-Type", "video/mp4"), ("Content-Range", "bytes \(start)-\(end)/\(file.count)")],
      body: Data(file[start...end]))
  }

  private func read(_ part: MediaPart) async throws -> Data {
    var all = Data()
    while let piece = try await part.body.next() { all.append(piece) }
    return all
  }

  private func rig(_ certificates: (any ClientIdentities)? = nil, _ anchors: [SecCertificate] = []) async throws -> ConnectionRig {
    let jar = ProxyCookies(SealedValue(MemoryVault(), "cookies"), now: { Date() })
    let rig = try await ConnectionRig(certificates: certificates, anchors: anchors, cookies: jar)
    rig.headers.value = [CustomHeader("X-Proxy", "secret")]
    rig.other.set("/v", .page(404))
    return rig
  }

  @Test func aPartOfAVideoComesFromTheServerWithTheSession() async throws {
    let rig = try await rig()
    let session = try await rig.signIn()
    rig.server["/api/v"] = { Self.ranged($0) }
    let part = try await rig.connection.video(session, ["v"], from: 100, count: 50)
    #expect(part.start == 100 && part.length == 50 && part.total == 5000 && part.isRanged && part.type == "video/mp4")
    #expect(try await read(part) == Self.file[100..<150])
    let asked = try #require(rig.server.sent("/api/v").last)
    #expect(asked["Range"] == "bytes=100-149" && asked["X-Proxy"] == "secret" && asked.cookie.contains("a-token"))
    let rest = try await rig.connection.video(session, ["v"], from: 4990)
    #expect(try await read(rest) == Self.file[4990...])
    #expect(rig.server.sent("/api/v").last?["Range"] == "bytes=4990-")
  }

  @Test func aFileIsFetchedByTheSameRules() async throws {
    let rig = try await rig()
    let session = try await rig.signIn()
    rig.server["/api/f"] = { Self.ranged($0) }
    let part = try await rig.connection.file(session, ["f"], query: [("edited", ["true"])], from: 4000)
    #expect(part.start == 4000 && part.total == 5000)
    #expect(try await read(part) == Self.file[4000...])
    let asked = try #require(rig.server.sent("/api/f").last)
    #expect(asked.query == "edited=true" && asked["Accept"] == "*/*" && asked.cookie.contains("a-token"))
    let elsewhere = rig.other.url("/v/f")
    rig.other["/v/f"] = { Self.ranged($0) }
    rig.server.set("/api/f", .redirect(elsewhere))
    let there = try await rig.connection.file(session, ["f"], query: [("edited", ["true"])], from: 4990)
    #expect(try await read(there) == Self.file[4990...])
    #expect(rig.other.sent("/v/f").allSatisfy { $0.cookie.isEmpty && $0["X-Proxy"] == nil })
  }

  @Test func aServerWithoutPartsGivesTheWholeVideo() async throws {
    let rig = try await rig()
    let session = try await rig.signIn()
    rig.server.set("/api/v", Reply(headers: [("Content-Type", "video/mp4")], body: Self.file))
    let part = try await rig.connection.video(session, ["v"], from: 100)
    #expect(part.start == 0 && part.total == 5000 && !part.isRanged)
    #expect(try await read(part) == Self.file)
  }

  @Test func anotherPartThanWasAskedForIsNone() async throws {
    let rig = try await rig()
    let session = try await rig.signIn()
    for range in ["bytes 0-9/5000", "bytes 100-90/5000", "bytes 100-9", "items 100-109/5000", "bytes 100-109/50", ""] {
      rig.server.set("/api/v", Reply(code: 206, headers: [("Content-Type", "video/mp4"), ("Content-Range", range)], body: Data(count: 10)))
      #expect(await kind { try await rig.connection.video(session, ["v"], from: 100) } == "unreachable", "\(range)")
    }
  }

  @Test func whatTheServerSaysOfAVideoItDoesNotGive() async throws {
    let rig = try await rig()
    let session = try await rig.signIn()
    for (code, what) in [(404, "gone"), (403, "forbidden"), (416, "gone"), (500, "unreachable")] {
      rig.server.set("/api/v", .json(#"{"message":"no"}"#, code))
      #expect(await kind { try await rig.connection.video(session, ["v"]) } == what, "\(code)")
    }
    rig.server.set("/api/v", .page())
    #expect(await kind { try await rig.connection.video(session, ["v"]) } == "unreachable", "a page where a video belongs")
  }

  // MARK: Elsewhere

  @Test func aVideoKeptElsewhereGetsNothingOfTheSession() async throws {
    let rig = try await rig()
    let session = try await rig.signIn(nil, rig.server.at("nas.lan").at("nas.lan", user: "u", password: "p"))
    rig.server.set("/api/v", .redirect(rig.other.at("bucket.test", "/v").text, 302).with("Set-Cookie", "proxy=here; Path=/; Max-Age=60"))
    rig.other["/v"] = { Self.ranged($0) }
    let part = try await rig.connection.video(session, ["v"], from: 7, count: 3)
    #expect(try await read(part) == Self.file[7..<10])
    #expect(part.total == 5000)
    let there = try #require(rig.other.sent("/v").last)
    #expect(there["Range"] == "bytes=7-9" && there.method == "GET")
    #expect(rig.secrets(at: rig.other).isEmpty && there.cookie == "" && there["Authorization"] == nil && there["X-Proxy"] == nil)
    #expect(rig.server.sent("/api/v").last?["Authorization"] != nil, "the server itself is asked with them")
  }

  @Test func everyHopIsHeldToTheRules() async throws {
    let rig = try await rig()
    let session = try await rig.signIn()
    rig.server.set("/api/v", .redirect(rig.other.at("bucket.test", "/a").text, 302))
    rig.other.set("/a", .redirect(rig.other.at("bucket.test", "/b").text, 302))
    rig.other["/b"] = { Self.ranged($0) }
    #expect(try await read(rig.connection.video(session, ["v"])) == Self.file)
    #expect(rig.other.paths == ["/a", "/b"] && rig.secrets(at: rig.other).isEmpty)
    rig.other.set("/b", .redirect(rig.other.at("bucket.test", "/a").text, 302))
    rig.other.forget()
    #expect(await kind { try await rig.connection.video(session, ["v"]) } == "unreachable")
    #expect(rig.other.requests.count == 5, "not for ever")
  }

  /// Where it is kept may take the request and never answer: the video is then given up, as a request to the server would be,
  /// rather than waited for as long as a stream may last.
  @Test func whereItIsKeptGivesNoAnswerAndIsGivenUp() async throws {
    // Only that wait is made short: the server itself is asked about with the system's timers, as everywhere else here.
    struct ShortHop: Timers {
      private let system = SystemTimers()
      var now: Double { system.now }
      func after(_ seconds: Double, _ action: @escaping @Sendable () -> Void) -> @Sendable () -> Void {
        system.after(seconds >= ServerConnection.hopPatience ? 5 : seconds, action)
      }
    }
    let rig = try await ConnectionRig(timers: ShortHop())
    let session = try await rig.signIn()
    rig.server.set("/api/v", .redirect(rig.other.at("bucket.test", "/v").text, 302))
    rig.other.set("/v", .silent)
    let start = ContinuousClock.now
    #expect(await kind { try await rig.connection.video(session, ["v"]) } == "unreachable")
    #expect(ContinuousClock.now - start < .seconds(20))
    #expect(rig.other.sent("/v").count == 1)
  }

  @Test func backAtTheServerItGetsNoTokenEither() async throws {
    let rig = try await rig()
    let session = try await rig.signIn()
    rig.server.set("/api/v", .redirect("/api/elsewhere", 302))
    rig.server["/api/elsewhere"] = { Self.ranged($0) }
    #expect(try await read(rig.connection.video(session, ["v"])) == Self.file)
    #expect(rig.server.sent("/api/elsewhere").last?.cookie == "")
  }

  @Test func httpsDoesNotGiveWayToHTTP() async throws {
    let identity = try TestIdentity.make("server", hosts: ["nas.lan", "localhost"])
    let rig = try await rig(nil, [identity.certificate])
    let secure = try await LocalServer(identity: identity)
    let session = try await rig.signIn(nil, secure.at("nas.lan"))
    secure.set("/api/v", .redirect(rig.other.at("bucket.test", "/v").text, 302))
    #expect(await kind { try await rig.connection.video(session, ["v"]) } == "unreachable")
    #expect(secure.sent("/api/v").count == 1 && rig.other.requests.isEmpty)
    secure.stop()
  }

  @Test func aPublicServersVideoIsNotFetchedFromBesideTheDevice() async throws {
    let rig = try await ConnectionRig(resolve: { host in [IPAddress(host.hasPrefix("lan") ? "192.168.1.1" : "203.0.113.7")!] })
    let session = try await rig.signIn(nil, rig.server.at("photos.example"))
    rig.other["/v"] = { Self.ranged($0) }
    for host in ["127.0.0.1", "lan.example", "router", "localhost"] {
      rig.server.set("/api/v", .redirect(rig.other.at(host, "/v").text, 302))
      #expect(await kind { try await rig.connection.video(session, ["v"]) } == "unreachable")
      #expect(rig.other.requests.isEmpty, "\(host)")
    }
    rig.server.set("/api/v", .redirect(rig.other.at("bucket.example", "/v").text, 302))
    #expect(try await read(rig.connection.video(session, ["v"])) == Self.file)
  }

  @Test func theCertificateIsShownToItsOwnServerOnly() async throws {
    let identity = try TestIdentity.make("server", hosts: ["bucket.test", "nas.lan"])
    let user = try TestIdentity.make("alice")
    struct Only: ClientIdentities {
      let user: TestIdentity
      func identity(_ host: String, _: Int) -> SecIdentity? { host == "nas.lan" ? user.identity : nil }
    }
    let rig = try await rig(Only(user: user), [identity.certificate])
    let secure = try await LocalServer(identity: identity, requiresClient: true)
    let bucket = try await LocalServer(identity: identity, requiresClient: true)
    secure.me("a-token", rig.alice)
    let session = try await rig.signIn(nil, secure.at("nas.lan"))
    secure["/api/v"] = { Self.ranged($0) }
    #expect(try await read(rig.connection.video(session, ["v"])) == Self.file)
    #expect(secure.sent("/api/v").last?.certificates == ["alice"])
    bucket["/v"] = { Self.ranged($0) }
    secure.set("/api/v", .redirect(bucket.at("bucket.test", "/v").text, 302))
    #expect(await kind { try await rig.connection.video(session, ["v"]) } != nil)
    #expect(bucket.requests.isEmpty, "it insisted, and was shown none")
    secure.stop()
    bucket.stop()
  }

  // MARK: Whose it is

  @Test func nothingIsAskedOnANetworkTheServerWasNotVerifiedOn() async throws {
    let rig = try await rig()
    let session = try await rig.signIn(nil, rig.server.at("nas.lan"))
    rig.server["/api/v"] = { Self.ranged($0) }
    #expect(try await read(rig.connection.video(session, ["v"])) == Self.file)
    rig.network.moveTo("cafe")
    rig.server.forget()
    #expect(await kind { try await rig.connection.video(session, ["v"]) } == "unverifiedNetwork")
    #expect(rig.server.sent("/api/v").isEmpty)
  }

  @Test func aVideoUnderWayEndsWithItsSession() async throws {
    let rig = try await rig()
    let session = try await rig.signIn()
    rig.server.set("/api/v", Reply(code: 206, headers: [("Content-Type", "video/mp4"), ("Content-Range", "bytes 0-9/10")], body: Data(count: 10), trickle: 1))
    let part = try await rig.connection.video(session, ["v"])
    _ = try await part.body.next()
    try await rig.sessions.signOut()
    await #expect(throws: (any Error).self) { while try await part.body.next() != nil {} }
    #expect(await kind { try await rig.connection.video(session, ["v"]) } == "unauthorized")
  }

  @Test func a401EndsTheSessionOnlyOfTheServerAndNeverOfWhereTheVideoIsKept() async throws {
    let rig = try await rig()
    let session = try await rig.signIn()
    rig.server.set("/api/v", .redirect(rig.other.at("bucket.test", "/v").text, 302))
    rig.other.set("/v", .json(#"{"message":"Invalid user token"}"#, 401))
    #expect(await kind { try await rig.connection.video(session, ["v"]) } == "unreachable")
    await aMoment()
    #expect(rig.sessions.active != nil)
    rig.endNow()
    rig.server.set("/api/v", .json(#"{"message":"Invalid user token"}"#, 401))
    #expect(await kind { try await rig.connection.video(session, ["v"]) } == "unauthorized")
    await eventually("the session is over") { rig.sessions.active == nil }
  }
}
