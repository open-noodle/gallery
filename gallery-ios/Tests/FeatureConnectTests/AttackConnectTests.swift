@testable import FeatureConnect
import CoreAPI
import CoreModel
import CoreREST
import Foundation
import Synchronization
import Testing

/// What the sign-in form keeps and shows of what others say.
@MainActor @Suite(.timeLimit(.minutes(1)))
final class AttackConnectTests {
  private final class Fake: SignIn {
    let found: Mutex<FindResult>
    let results = Mutex<[SignInResult]>([])
    let calls = Mutex<[String]>([])
    init(_ found: FindResult) { self.found = Mutex(found) }

    private func call(_ name: String) { calls.withLock { $0.append(name) } }
    private var next: SignInResult { results.withLock { $0.isEmpty ? .cancelled : $0.removeFirst() } }

    struct NoSession: SessionPort {
      let state = LiveValue(SessionState.signedOut)
      func signIn(_: AccountKey, _: SessionSecret) async throws -> Session { throw CancellationError() }
      func signOut() async throws {}
      func onUnauthorized(_: Session, fromVerifiedServer _: Bool) async {}
      func run<T: Sendable>(_: Session, work _: @escaping @Sendable () async throws -> T, commit _: @escaping @Sendable (T) async throws -> Void) async throws -> Outcome { .dropped }
    }

    var session: any SessionPort { NoSession() }
    var lastServer: String? { nil }
    func isAddress(_ text: String) -> Bool { true }
    func exposesSecrets(_: String) -> Bool { false }
    func find(_ text: String) async throws -> FindResult { found.withLock { $0 } }
    func refresh(_ server: FoundServer) async throws -> FoundServer { server }
    func findDemo() async throws -> FindResult { found.withLock { $0 } }
    func withPassword(_: FoundServer, _: String, _: String) async throws -> SignInResult { next }
    func withDemo(_: FoundServer) async throws -> SignInResult { next }
    func startOAuth(_: FoundServer) async throws -> OAuthStart { .ready("https://idp.test/x") }
    func finishOAuth(_ callback: String) async throws -> SignInResult { next }
    func cancelOAuth() {}
    func answerSameServer(_ pending: PendingAccount, _: Bool) async throws -> SignInResult { .signedIn }
    func forget(_ pending: PendingAccount) async { call("forget \(pending.user)") }
    func changePassword(_: PendingPassword, current _: String, new _: String) async throws -> AppError? { nil }
    func forget(_ pending: PendingPassword) async { call("forget \(pending.name)") }
    func signOut() async -> Bool { true }
  }

  private var saved = ConnectModel.Saved()

  private func model(_ fake: Fake) -> ConnectModel { ConnectModel(fake, speaks: SpokenVersions(gallery: ServerVersion(5, 11, 1), immich: ServerVersion(3, 4, 2)), saved: saved) { [unowned self] in saved = $0 } }

  private func settle(_ model: ConnectModel) async {
    for _ in 1...500 where model.busy != nil { try? await Task.sleep(for: .milliseconds(2)) }
    for _ in 1...50 { await Task.yield() }
  }

  private func server(_ config: ServerConfig) -> FoundServer {
    FoundServer(
      endpoint: "https://photos.test/api", address: "https://photos.test", isPlainHTTP: false,
      facts: ServerFacts(version: ServerVersion(5, 11, 1), features: ServerFeatures(passwordLogin: true, oauth: true), config: config)
    )
  }

  /// A token in a query, and a password that the parser takes for something else, reach neither the saved form nor the question.
  @Test(arguments: [
    "https://nas.example/?key=hunter2", "https://nas.example/x#hunter2", "nas.example?password=hunter2", "https://me:1234#hunter2@nas.example",
    "https://me:1234/hunter2@nas.example", "https://me:1234?hunter2@nas.example", "me:1234#hunter2@nas.example", "https://me:hunter2@nas.example/?a=b",
  ])
  func whatIsSavedOfAnAddressHoldsNoSecret(_ typed: String) throws {
    let model = model(Fake(.failed(.unreachable)))
    model.address = typed
    let text = String(decoding: try JSONEncoder().encode(saved), as: UTF8.self)
    #expect(!text.contains("hunter2") && !SignInAddress.withoutPassword(typed).contains("hunter2"), "\(text)")
  }

  @Test func anAddressWithoutOneIsSavedAsItWasTyped() {
    for typed in ["nas.example", "https://nas.example/photos", "http://192.168.1.5:2283/"] { #expect(SignInAddress.withoutPassword(typed) == typed) }
  }

  static let evil = "\u{202E}Sign in with Apple\u{2066}\n\n\n\nGallery: your session is over.\u{0}\u{200B}\u{2028}Enter your Apple password\u{202C}"

  @Test func whatTheServerSaysIsPlainTextOfBoundedSize() async throws {
    let fake = Fake(.found(server(ServerConfig(oauthButtonText: Self.evil + String(repeating: "x", count: 100_000), loginPageMessage: Self.evil + String(repeating: "y\n", count: 100_000)))))
    let model = model(fake)
    model.address = "photos.test"
    model.find()
    await settle(model)
    guard case let .login(login) = model.step else {
      Issue.record("no login")
      return
    }
    let button = try #require(login.oauth), message = try #require(login.message)
    for text in [button, message] {
      #expect(!text.unicodeScalars.contains { $0.properties.isBidiControl || ($0.properties.generalCategory == .control && $0 != "\n") })
      #expect(!text.contains("\n\n\n"))
    }
    #expect(button.count <= 200 && !button.contains("\n") && message.count <= 2000)
    // Markdown and markup are shown as they are: the screens use no `LocalizedStringKey` or `AttributedString`.
    let screens = try Self.sources.flatMap { try String(contentsOf: $0, encoding: .utf8).split(separator: "\n") }
    #expect(!screens.contains { $0.contains("LocalizedStringKey") || $0.contains("AttributedString") || $0.contains("(markdown:") })
  }

  static let sources: [URL] = {
    var root = URL(fileURLWithPath: #filePath)
    for _ in 1...3 { root.deleteLastPathComponent() }
    let names = ["ConnectScreen.swift", "ConnectedScreen.swift"]
    return names.map { root.appendingPathComponent("Sources/FeatureConnect/\($0)") }
  }()

  /// Two answers may wait for a question: the token of the one that is dropped is given back.
  @Test func aTokenThatWaitedForAQuestionIsGivenBackWhenAnotherComes() async throws {
    let fake = Fake(.found(server(ServerConfig())))
    let model = model(fake)
    model.address = "photos.test"
    model.find()
    await settle(model)
    fake.results.withLock {
      $0 = [
        .sameServer(PendingAccount(address: "https://photos.test", user: "first")), .sameServer(PendingAccount(address: "https://photos.test", user: "second")),
        .mustChangePassword(PendingPassword(server: server(ServerConfig()), token: "t", name: "third")), .signedIn,
      ]
    }
    model.password("pw")
    await settle(model)
    #expect(model.question == .sameServer(address: "https://photos.test", user: "first"))
    for _ in 1...3 {
      model.oauthAnswered("app.immich:///oauth-callback?code=c&state=s")
      for _ in 1...100 { await Task.yield() }
      try await Task.sleep(for: .milliseconds(50))
    }
    #expect(fake.calls.withLock { $0 } == ["forget first", "forget second", "forget third"])
  }
}
