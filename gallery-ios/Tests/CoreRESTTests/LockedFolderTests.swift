import CoreAPI
import CoreHTTP
import CoreModel
import Foundation
import Synchronization
import Testing

@testable import CoreREST

/// The locked folder against a server that behaves as Gallery's and Immich's do (Android's recordings, `contracts/locked`), 30.1.
@Suite(.timeLimit(.minutes(1)))
struct LockedFolderTests {
  /// The server's side of it: the PIN, the password, whether the session is elevated, and what it was asked.
  final class PinServer: HTTPTransport {
    struct Asked: Sendable, Equatable {
      let method: String
      let path: String
      let query: String
      let body: String
    }

    struct State {
      var pin: String?
      var password = "secret"
      var isElevated = false
      var knowsPins = true
      var failing: AppError?
      var asked: [Asked] = []
      var holdUnlock = false
      var held: [CheckedContinuation<Void, Never>] = []
    }

    let state = Mutex(State())

    init(pin: String? = nil) { state.withLock { $0.pin = pin } }

    var asked: [Asked] { state.withLock { $0.asked } }
    var isElevated: Bool { state.withLock { $0.isElevated } }
    func asked(_ path: String) -> Int { asked.filter { $0.path == path }.count }

    func release() {
      let held = state.withLock { state in
        defer { state.held = [] }
        state.holdUnlock = false
        return state.held
      }
      held.forEach { $0.resume() }
    }

    func execute(_ request: ApiRequest) async throws -> Data {
      let body = request.body.map { String(decoding: $0, as: UTF8.self) } ?? ""
      let path = request.path.joined(separator: "/")
      let asked = Asked(method: request.method, path: path, query: "\(request.query)", body: body)
      let (failing, holds) = state.withLock { state in
        state.asked.append(asked)
        return (state.failing, state.holdUnlock && path == "auth/session/unlock")
      }
      if holds { await withCheckedContinuation { caller in state.withLock { $0.held.append(caller) } } }
      if let failing { throw failing }
      let fields = (parsedJSON(request.body ?? Data()) as? [String: String]) ?? [:]
      return try state.withLock { state -> Data in
        switch (request.method, path) {
        case ("GET", "auth/status"):
          guard state.knowsPins else { return Data(#"{"password":true}"#.utf8) }
          return Data(#"{"pinCode":\#(state.pin != nil),"password":true,"isElevated":\#(state.isElevated)}"#.utf8)
        case ("POST", "auth/pin-code"):
          guard state.pin == nil else { throw AppError.validation("User already has a PIN code") }
          state.pin = fields["pinCode"]
        case ("PUT", "auth/pin-code"):
          guard let pin = state.pin else { throw AppError.validation("User does not have a PIN code") }
          guard fields["pinCode"] == pin else { throw AppError.validation("Wrong PIN code") }
          state.pin = fields["newPinCode"]
        case ("DELETE", "auth/pin-code"):
          guard fields["password"] == state.password else { throw AppError.validation("Wrong password") }
          state.pin = nil
          state.isElevated = false
        case ("POST", "auth/session/unlock"):
          guard let pin = state.pin else { throw AppError.validation("User does not have a PIN code") }
          guard fields["pinCode"] == pin else { throw AppError.validation("Wrong PIN code") }
          state.isElevated = true
        case ("POST", "auth/session/lock"): state.isElevated = false
        default: throw AppError.gone
        }
        return Data()
      }
    }
  }

  struct Sessions: SessionPort {
    let state: LiveValue<SessionState>
    func signIn(_: AccountKey, _: SessionSecret) async throws -> Session { throw CancellationError() }
    func signOut() async throws {}
    func onUnauthorized(_: Session, fromVerifiedServer _: Bool) async {}
    func run<T: Sendable>(
      _ session: Session, work: @escaping @Sendable () async throws -> T, commit: @escaping @Sendable (T) async throws -> Void
    ) async throws -> Outcome {
      let done = try await work()
      guard state.value == .active(session) else { return .dropped }
      try await commit(done)
      return .committed
    }
  }

  final class Mark: OpenMark {
    let isOn = Mutex(false)
    func isSet() -> Bool { isOn.withLock { $0 } }
    func set(_ open: Bool) { isOn.withLock { $0 = open } }
  }

  static let anna = Session(account: AccountKey(userId: .number(1), local: "anna"), generation: 1)
  static let pin = PinCode("123456")!
  static let wrong = PinCode("654321")!

  let server: PinServer
  let sessions = Sessions(state: LiveValue(.active(anna)))
  let link = LiveValue<ServerLink?>(ServerLink(address: "https://photos.example", state: .reachable))
  let mark = Mark()
  let logged = Shared<[String]>([])

  init() { server = PinServer(pin: "123456") }

  func folder(_ timing: LockedTiming = LockedTiming(retry: .milliseconds(50))) -> LiveLockedFolder {
    let server = server, logged = logged
    return LiveLockedFolder(
      sessions, link: link, mark: mark, transport: { _ in server }, timing: timing,
      log: { what, error in logged.change { $0.append("\(what) \(error)") } }
    )
  }

  // MARK: Opening (30.1)

  @Test func aWrongPinOpensNothingAndTheRightOneOpens() async {
    let folder = folder()
    #expect(await folder.open(Self.wrong) == .wrong)
    #expect(!folder.isOpen.value && !server.isElevated && !mark.isSet())
    #expect(await folder.open(Self.pin) == .done)
    #expect(folder.isOpen.value && server.isElevated)
  }

  @Test func nothingIsOpenBeforeTheServerSaidSo() async {
    let folder = folder()
    server.state.withLock { $0.holdUnlock = true }
    let opening = Task { await folder.open(Self.pin) }
    await eventually("asked") { server.asked("auth/session/unlock") == 1 }
    #expect(!folder.isOpen.value)
    server.release()
    #expect(await opening.value == .done)
    #expect(folder.isOpen.value)
  }

  @Test func aRefusalLeavesItClosedAndTheServerIsToldToLockInCase() async {
    let folder = folder()
    server.state.withLock { $0.failing = .unreachable }
    #expect(await folder.open(Self.pin) == .failed(.unreachable))
    #expect(!folder.isOpen.value)
    // It may have heard it and lost only its answer.
    #expect(mark.isSet())
    server.state.withLock { $0.failing = nil }
    await eventually("locked") { server.asked("auth/session/lock") >= 1 && !mark.isSet() }
  }

  @Test func closedWhileItWasAskedItStaysClosedAndTheServerLocks() async {
    let folder = folder()
    server.state.withLock { $0.holdUnlock = true }
    let opening = Task { await folder.open(Self.pin) }
    await eventually("asked") { server.asked("auth/session/unlock") == 1 }
    folder.close()
    server.release()
    #expect(await opening.value == .done)
    #expect(!folder.isOpen.value)
    await eventually("locked") { !server.isElevated && server.asked("auth/session/lock") == 1 }
  }

  // MARK: Closing: leaving, background, server, session, time

  @Test func closingIsAtOnceHereAndTheServerIsToldAfter() async {
    let folder = folder()
    _ = await folder.open(Self.pin)
    folder.close()
    #expect(!folder.isOpen.value)
    await eventually("locked") { !server.isElevated && !mark.isSet() }
    #expect(server.asked("auth/session/lock") == 1)
  }

  @Test func theSessionEndingClosesIt() async {
    let folder = folder()
    _ = await folder.open(Self.pin)
    sessions.state.set(.signedOut)
    await eventually("closed") { !folder.isOpen.value }
  }

  @Test func theServerGoingAwayClosesIt() async {
    let folder = folder()
    _ = await folder.open(Self.pin)
    link.set(ServerLink(address: "https://photos.example", state: .unreachable))
    await eventually("closed") { !folder.isOpen.value }
    // Told once it can be.
    #expect(server.isElevated)
    link.set(ServerLink(address: "https://photos.example", state: .reachable))
    await eventually("locked") { !server.isElevated }
  }

  @Test func untouchedForAWhileItCloses() async {
    let folder = folder(LockedTiming(idle: .milliseconds(300), retry: .milliseconds(50)))
    _ = await folder.open(Self.pin)
    for _ in 0..<4 {
      try? await Task.sleep(for: .milliseconds(150))
      folder.touched()
    }
    #expect(folder.isOpen.value, "touched, it stays")
    await eventually("closed") { !folder.isOpen.value }
  }

  @Test func whenTheServerEndsTheElevationItClosesHere() async {
    let folder = folder(LockedTiming(check: .milliseconds(100), retry: .milliseconds(50)))
    _ = await folder.open(Self.pin)
    server.state.withLock { $0.isElevated = false }
    await eventually("closed") { !folder.isOpen.value }
  }

  @Test func anElevationAProcessLeftBehindIsLockedAtTheStart() async {
    server.state.withLock { $0.isElevated = true }
    mark.set(true)
    let folder = folder()
    await eventually("locked") { !server.isElevated && !mark.isSet() }
    #expect(!folder.isOpen.value, "every process begins closed")
  }

  @Test func anElevationNobodyKnewOfIsLockedWhenTheStatusSaysSo() async throws {
    server.state.withLock { $0.isElevated = true }
    let folder = folder()
    let facts = try await folder.facts()
    #expect(facts == PinFacts(hasPin: true, hasPassword: true))
    #expect(!folder.isOpen.value)
    await eventually("locked") { !server.isElevated }
  }

  // MARK: The PIN

  @Test func aPinIsMadeChangedAndResetWithThePassword() async throws {
    let server = PinServer()
    let folder = LiveLockedFolder(sessions, link: link, mark: mark, transport: { _ in server })
    #expect(try await folder.facts().hasPin == false)
    #expect(await folder.open(Self.pin) == .noPin)
    #expect(await folder.create(Self.pin) == .done)
    #expect(await folder.create(Self.pin) == .hasPin)
    #expect(await folder.change(Self.wrong, to: Self.wrong) == .wrong)
    #expect(await folder.change(Self.pin, to: Self.wrong) == .done)
    #expect(await folder.open(Self.wrong) == .done)
    #expect(await folder.reset(password: "nope") == .wrong)
    #expect(folder.isOpen.value)
    #expect(await folder.reset(password: "secret") == .done)
    #expect(!folder.isOpen.value, "a reset locks every session")
    #expect(try await folder.facts().hasPin == false)
  }

  @Test func aServerWithoutTheFolderSaysSo() async {
    server.state.withLock { $0.knowsPins = false }
    await #expect(throws: AppError.self) { try await folder().facts() }
    do {
      _ = try await folder().facts()
    } catch {
      #expect((error as? AppError)?.kind == .unsupported)
    }
  }

  @Test func theServersWordsAreItsAnswers() {
    #expect(LiveLockedFolder.answer(.validation("Wrong PIN code")) == .wrong)
    #expect(LiveLockedFolder.answer(.validation("Wrong password")) == .wrong)
    #expect(LiveLockedFolder.answer(.validation("User does not have a PIN code")) == .noPin)
    #expect(LiveLockedFolder.answer(.validation("User already has a PIN code")) == .hasPin)
    #expect(LiveLockedFolder.answer(.validation("Validation failed")) == .failed(.validation))
    #expect(LiveLockedFolder.answer(.offline) == .failed(.offline))
  }

  // MARK: The PIN goes to the server and nowhere else

  @Test func thePinIsInTheBodiesOfItsRequestsAlone() async throws {
    let folder = folder()
    _ = await folder.open(Self.wrong)
    _ = await folder.open(Self.pin)
    _ = await folder.change(Self.pin, to: PinCode("246802")!)
    server.state.withLock { $0.failing = .validation("Wrong PIN code 123456") }
    _ = await folder.open(Self.pin)
    server.state.withLock { $0.failing = nil }
    folder.close()
    await eventually("locked") { !server.isElevated }
    for asked in server.asked {
      for digits in ["123456", "654321", "246802"] {
        #expect(!asked.path.contains(digits) && !asked.query.contains(digits))
        if !asked.body.isEmpty { #expect(["auth/session/unlock", "auth/pin-code"].contains(asked.path)) }
      }
    }
    #expect(logged.value.allSatisfy { !$0.contains("123456") && !$0.contains("246802") })
  }

  @Test func aPinNeverPrints() {
    let pin = Self.pin
    for text in ["\(pin)", String(describing: pin), String(reflecting: pin), "\([pin])", "\(Optional(pin) as Any)"] {
      #expect(!text.contains("123456"), "\(text)")
    }
    var dumped = ""
    dump(pin, to: &dumped)
    #expect(!dumped.contains("123456"))
    #expect(PinCode("12345") == nil && PinCode("1234567") == nil && PinCode("12345a") == nil && PinCode("１２３４５６") == nil)
  }

  @Test func theRedactorTakesAPinOutOfALog() {
    let redactor = Redactor()
    let text = redactor.redact(#"{"pinCode":"123456","newPinCode":"246802"} pin_code=111111"#)
    #expect(!text.contains("123456") && !text.contains("246802") && !text.contains("111111"), "\(text)")
  }
}
