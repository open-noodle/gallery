@testable import FeatureConnect
import CoreAPI
import CoreModel
import CoreREST
import Foundation
import Synchronization
import Testing

/// Android's `ConnectModelTest`, by name: the flows of `login_form.dart`, `change_password_form.dart`, `demo_login_button.dart`.
@MainActor @Suite(.timeLimit(.minutes(1)))
final class ConnectModelTests {
  private final class Fake: SignIn {
    struct State {
      var calls: [String] = []
      var found = FindResult.failed(.unreachable)
      var result = SignInResult.signedIn
      var oauth = OAuthStart.ready("https://idp.test/x")
      var changeError: AppError?
      var secrets = false
      var refreshed: FoundServer?
      var last: String?
      var waits = false
      var localNetwork = [CheckedContinuation<Bool, Never>]()
      var cancelled = false
    }

    let state = Mutex(State())
    var calls: [String] { state.withLock { $0.calls } }
    func set(_ change: (inout State) -> Void) { state.withLock { change(&$0) } }
    private func call(_ name: String) { state.withLock { $0.calls.append(name) } }

    private func wait() async throws {
      while state.withLock({ $0.waits }) {
        do {
          try await Task.sleep(for: .milliseconds(2))
        } catch {
          state.withLock { $0.cancelled = true }
          throw error
        }
      }
    }

    private struct NoSession: SessionPort {
      let state = LiveValue(SessionState.signedOut)
      func signIn(_: AccountKey, _: SessionSecret) async throws -> Session { throw CancellationError() }
      func signOut() async throws {}
      func onUnauthorized(_: Session, fromVerifiedServer _: Bool) async {}
      func run<T: Sendable>(_: Session, work _: @escaping @Sendable () async throws -> T, commit _: @escaping @Sendable (T) async throws -> Void) async throws -> Outcome { .dropped }
    }

    var session: any SessionPort { NoSession() }
    var lastServer: String? { state.withLock { $0.last } }
    func isAddress(_ text: String) -> Bool { !text.contains("ftp:") }
    func exposesSecrets(_ text: String) -> Bool { state.withLock { $0.secrets } && text.hasPrefix("http:") }

    func find(_ text: String) async throws -> FindResult {
      call("find \(text)")
      try await wait()
      return state.withLock { $0.found }
    }

    func localNetworkOpened(_ text: String) async -> Bool {
      call("until allowed \(text)")
      return await withCheckedContinuation { later in state.withLock { $0.localNetwork.append(later) } }
    }

    /// The user answered for the local network, or nobody waits any more.
    func allowed(_ yes: Bool) { state.withLock { defer { $0.localNetwork = [] }; return $0.localNetwork }.forEach { $0.resume(returning: yes) } }

    func refresh(_ server: FoundServer) async throws -> FoundServer {
      call("refresh")
      return state.withLock { $0.refreshed } ?? server
    }

    func findDemo() async throws -> FindResult {
      call("findDemo")
      return state.withLock { $0.found }
    }

    func withPassword(_ server: FoundServer, _ email: String, _ password: String) async throws -> SignInResult {
      call("password \(server.address) \(email) \(password)")
      try await wait()
      return state.withLock { $0.result }
    }

    func withDemo(_: FoundServer) async throws -> SignInResult {
      call("demo")
      try await wait()
      return state.withLock { $0.result }
    }

    func startOAuth(_: FoundServer) async throws -> OAuthStart {
      call("startOAuth")
      return state.withLock { $0.oauth }
    }

    func cancelOAuth() { call("cancelOAuth") }

    func finishOAuth(_ callback: String) async throws -> SignInResult {
      guard callback.contains("state=state") else { return .notOurs }
      call("finishOAuth \(callback)")
      return state.withLock { $0.result }
    }

    func answerSameServer(_ pending: PendingAccount, _ same: Bool) async throws -> SignInResult {
      call("sameServer \(pending.address) \(same)")
      return .signedIn
    }

    func forget(_: PendingAccount) async { call("forgetAccount") }

    func changePassword(_: PendingPassword, current: String, new: String) async throws -> AppError? {
      call("change \(current) \(new)")
      return state.withLock { $0.changeError }
    }

    func forget(_: PendingPassword) async { call("forget") }

    func signOut() async -> Bool {
      call("signOut")
      return true
    }
  }

  private let fake = Fake()
  private var saved = ConnectModel.Saved()
  private let ours = "app.immich:///oauth-callback?code=c&state=state"

  private func server(
    _ address: String = "https://photos.test", plain: Bool = false,
    features: ServerFeatures? = ServerFeatures(passwordLogin: true, oauth: true, peopleStatistics: false),
    config: ServerConfig? = ServerConfig(oauthButtonText: "Sign in with Test IdP"), version: ServerVersion? = ServerVersion(5, 11, 1)
  ) -> FoundServer {
    FoundServer(endpoint: "\(address)/api", address: address, isPlainHTTP: plain, facts: ServerFacts(version: version, features: features, config: config))
  }

  private var https: FoundServer { server() }
  private var http: FoundServer { server("http://nas.local", plain: true) }

  private func model() -> ConnectModel { ConnectModel(fake, speaks: SpokenVersions(gallery: ServerVersion(5, 11, 1), immich: ServerVersion(3, 4, 2)), saved: saved) { [unowned self] in saved = $0 } }

  /// Lets what was started run as far as it gets.
  private func settle(_ model: ConnectModel) async {
    for _ in 1...200 where model.busy != nil { try? await Task.sleep(for: .milliseconds(2)) }
    for _ in 1...20 { await Task.yield() }
  }

  private func atLogin(_ server: FoundServer? = nil) async -> ConnectModel {
    let server = server ?? https
    fake.set { $0.found = .found(server) }
    let model = model()
    model.address = server.address
    model.find()
    await settle(model)
    fake.set { $0.calls = [] }
    return model
  }

  private func login(_ model: ConnectModel) throws -> Step.Login {
    guard case let .login(login) = model.step else { throw CancellationError() }
    return login
  }

  @Test func theFormStartsWithTheLastServer() {
    fake.set { $0.last = "https://photos.test" }
    #expect(model().address == "https://photos.test")
    saved.address = ""
    #expect(model().address == "", "but not over what the user cleared")
  }

  @Test func anEmptyOrImpossibleAddressAsksNobody() async {
    let model = model()
    model.find()
    #expect(model.problem == .emptyAddress)
    model.address = "ftp://x"
    #expect(model.problem == nil, "typing clears it")
    model.find()
    await settle(model)
    #expect(model.problem == .find(.invalidAddress) && fake.calls.isEmpty)
  }

  /// Given a server the app may not reach on the local network, when the user allows it, then it is looked for again without a
  /// tap. Not once they typed another address, or while the answer stays no.
  @Test func theSearchGoesOnWhenTheLocalNetworkIsAllowed() async {
    fake.set { $0.found = .failed(.localNetwork) }
    let model = model()
    model.address = "nas.test"
    model.find()
    await settle(model)
    #expect(model.problem == .find(.localNetwork) && model.step == .address)
    #expect(fake.calls == ["find nas.test", "until allowed nas.test"])
    fake.set { $0.found = .found(self.http) }
    fake.allowed(true)
    for _ in 1...200 where model.step == .address { try? await Task.sleep(for: .milliseconds(2)) }
    #expect(model.problem == nil && model.step != .address)
  }

  @Test func theSearchDoesNotGoOnForAnAddressThatIsNotThereAnyMore() async {
    fake.set { $0.found = .failed(.localNetwork) }
    let model = model()
    model.address = "nas.test"
    model.find()
    await settle(model)
    model.address = "other.test"
    fake.allowed(true)
    await settle(model)
    #expect(model.problem == nil && fake.calls == ["find nas.test", "until allowed nas.test"])
    model.find()
    await settle(model)
    fake.allowed(false)
    await settle(model)
    #expect(model.problem == .find(.localNetwork), "the message stays while the answer is no")
    #expect(fake.calls.filter { $0.hasPrefix("find") } == ["find nas.test", "find other.test"])
  }

  @Test func eachWayOfNotFindingAServerIsSaid() async {
    let model = model()
    model.address = "photos.test"
    for reason in FindResult.Reason.allCases {
      fake.set { $0.found = .failed(reason) }
      model.find()
      await settle(model)
      #expect(model.problem == .find(reason) && model.step == .address)
    }
  }

  @Test func aFoundServerOffersWhatItHas() async throws {
    let usual = try await login(atLogin())
    #expect(usual == Step.Login(address: "https://photos.test", password: true, oauth: "Sign in with Test IdP", message: nil, mismatch: nil, unknown: false))
    #expect(try await login(atLogin(server(features: ServerFeatures(passwordLogin: false, oauth: true)))).password == false)
    #expect(try await login(atLogin(server(config: ServerConfig(oauthButtonText: "")))).oauth == "OAuth")
    #expect(try await login(atLogin(server(config: nil))).oauth == "OAuth")
    let disabled = try await login(atLogin(server(features: ServerFeatures(passwordLogin: false, oauth: false))))
    #expect(!disabled.password && disabled.oauth == nil)
    #expect(try await login(atLogin(server(config: ServerConfig(loginPageMessage: "Welcome")))).message == "Welcome")
    #expect(try await login(atLogin(server(version: ServerVersion(6, 0, 0)))).mismatch == .appTooOld)
    #expect(try await login(atLogin(server(version: ServerVersion(1, 140, 0)))).mismatch == .serverTooOld)
    #expect(try await login(atLogin(server(version: nil))).mismatch == nil)
  }

  @Test func aServerThatDidNotSayHowItSignsInStillTakesAPasswordAndCanBeAskedAgain() async throws {
    let model = await atLogin(server(features: nil))
    let unknown = try login(model)
    #expect(unknown.unknown && unknown.password && unknown.oauth == nil)
    fake.set { [https] in $0.refreshed = https }
    model.retryOptions()
    await settle(model)
    let known = try login(model)
    #expect(!known.unknown && known.oauth == "Sign in with Test IdP")
  }

  @Test func aRedirectElsewhereIsFollowedOnlyWhenTheUserAgrees() async throws {
    let model = model()
    model.address = "photos.test"
    fake.set { $0.found = .redirects(from: "https://photos.test", to: "https://other.test") }
    model.find()
    await settle(model)
    #expect(model.question == .redirect(from: "https://photos.test", to: "https://other.test"))
    model.answer(false)
    await settle(model)
    #expect(fake.calls == ["find photos.test"] && model.question == nil)
    model.find()
    await settle(model)
    let other = server("https://other.test")
    fake.set { $0.found = .found(other) }
    model.answer(true)
    await settle(model)
    #expect(fake.calls.last == "find https://other.test")
    #expect(try login(model).address == "https://other.test")
  }

  @Test func credentialsGoOverPlainHTTPOnlyAfterTheWarningWhichIsGivenOnce() async {
    let model = await atLogin(http)
    model.email = "a@b"
    model.password("pw")
    #expect(model.question == .plainHTTP(server: "http://nas.local") && fake.calls.isEmpty)
    model.answer(false)
    model.oauth()
    #expect(model.question == .plainHTTP(server: "http://nas.local"))
    model.answer(false)
    await settle(model)
    #expect(fake.calls.isEmpty)
    fake.set { $0.result = .failed(.unauthorized) }
    model.password("pw")
    model.answer(true)
    await settle(model)
    #expect(fake.calls == ["password http://nas.local a@b pw"])
    model.password("pw2")
    #expect(model.question == nil)
    await settle(model)
    #expect(fake.calls.last == "password http://nas.local a@b pw2")
  }

  @Test func httpsAsksNothing() async {
    let model = await atLogin()
    model.password("pw")
    await settle(model)
    #expect(fake.calls == ["password https://photos.test  pw"])
  }

  @Test func headersAndProxyPasswordsAreWarnedAboutBeforeTheFirstRequest() async {
    fake.set { $0.secrets = true }
    let model = model(), http = http
    model.address = "http://u:pw@nas.local"
    model.find()
    await settle(model)
    #expect(model.question == .plainHTTP(server: "http://nas.local"), "without the password itself")
    #expect(fake.calls.isEmpty)
    fake.set { $0.found = .found(http) }
    model.answer(true)
    await settle(model)
    #expect(fake.calls == ["find http://u:pw@nas.local"])
  }

  @Test func whatWentWrongWithAPasswordIsSaidInItsOwnWords() async {
    let model = await atLogin()
    for (error, problem) in [
      (AppError.unauthorized, Problem.wrongPassword), (.validation("Too short"), .refused("Too short")), (.unreachable, .unreachable),
      (.offline, .unreachable), (.localNetworkNotAllowed, .localNetwork), (.bug(CancellationError()), .notSaved),
    ] {
      fake.set { $0.result = .failed(error) }
      model.password("pw")
      await settle(model)
      #expect(model.problem == problem && model.busy == nil)
    }
    model.email = "x"
    #expect(model.problem == nil)
  }

  @Test func anEmailThatIsNoneIsNotSent() async {
    for (email, error) in [
      ("", nil), ("a@b", nil), ("a@b ", InvalidEmail.trailingSpace), (" a@b", .leadingSpace), ("a b@c", .noEmail), ("ab", .noEmail),
    ] { #expect(ConnectModel.emailError(email) == error, "\(email)") }
    let model = await atLogin()
    model.email = "ab"
    model.password("pw")
    await settle(model)
    #expect(fake.calls.isEmpty)
  }

  @Test func oneThingAtATimeAndBackEndsIt() async {
    let model = await atLogin()
    fake.set { $0.waits = true }
    model.password("pw")
    for _ in 1...20 { await Task.yield() }
    #expect(model.busy == .password)
    model.password("pw")
    model.oauth()
    #expect(model.back())
    #expect(model.step == .address && model.busy == nil)
    try? await Task.sleep(for: .milliseconds(50))
    #expect(fake.calls == ["password https://photos.test  pw", "cancelOAuth"])
    #expect(fake.state.withLock { $0.cancelled }, "the request too")
    #expect(!model.back(), "the first step leaves")
  }

  /// The answer was on its way when the user left.
  @Test func whoLeftIsTakenNowhereAndWhatWaitedForThemIsGivenBack() async {
    let model = await atLogin()
    fake.set { [https] in $0.result = .mustChangePassword(PendingPassword(server: https, token: "t", name: "Carol")) }
    model.password("pw")
    model.back()
    await settle(model)
    try? await Task.sleep(for: .milliseconds(50))
    #expect(model.step == .address)
    #expect(fake.calls.contains("forget") == fake.calls.contains("password https://photos.test  pw"))
  }

  @Test func signedInTheFormForgets() async {
    let model = await atLogin()
    model.email = "a@b"
    model.password("pw")
    await settle(model)
    #expect(model.address == "https://photos.test" && model.email == "" && model.step == .address)
    #expect(saved == ConnectModel.Saved())
  }

  @Test func theFormSurvivesTheProcessWithoutAPassword() async throws {
    let first = await atLogin(http)
    first.email = "a@b"
    fake.set { $0.result = .failed(.unauthorized) }
    first.password("hunter2")
    first.answer(true)
    await settle(first)
    let text = String(decoding: try JSONEncoder().encode(saved), as: UTF8.self)
    #expect(!text.contains("hunter2"))
    saved = try JSONDecoder().decode(ConnectModel.Saved.self, from: Data(text.utf8))
    fake.set { $0.calls = [] }
    let again = model()
    #expect(again.address == first.address && again.email == "a@b" && again.step == first.step)
    #expect(fake.calls.isEmpty, "and asks nobody")
  }

  private final class Kept: SettingsStore {
    let text = Mutex<String?>(nil)
    func read() -> String? { text.withLock { $0 } }
    func write(_ text: String) { self.text.withLock { $0 = text } }
  }

  /// The system drops a scene's state when the app is closed from the switcher: the address typed before is kept in the app's
  /// settings, never with a password in it, and forgotten once somebody signed in.
  @Test func anAddressTypedSurvivesAStartWithoutTheScenesState() async {
    let store = Kept(), kept = AppSettingsPort(store)
    let speaks = SpokenVersions(gallery: ServerVersion(5, 11, 1), immich: ServerVersion(3, 4, 2))
    let first = ConnectModel(fake, speaks: speaks, kept: kept)
    first.address = "https://user:hunter2@photos.test"
    let again = ConnectModel(fake, speaks: speaks, kept: AppSettingsPort(store))
    #expect(again.address == "https://photos.test")
    fake.set { [https] in $0.found = .found(https) }
    again.find()
    await settle(again)
    fake.set { $0.result = .signedIn }
    again.email = "a@b"
    again.password("pw")
    await settle(again)
    #expect(ConnectModel(fake, speaks: speaks, kept: AppSettingsPort(store)).address == "", "signed in: the next one starts over")
  }

  // MARK: Forced password change

  private func atChange() async -> ConnectModel {
    let model = await atLogin()
    fake.set { [https] in $0.result = .mustChangePassword(PendingPassword(server: https, token: "t", name: "Carol")) }
    model.password("pw")
    await settle(model)
    fake.set { $0.calls = [] }
    return model
  }

  @Test func aPasswordThatMustBeChangedIsChangedAndThenTheUserSignsIn() async throws {
    let model = await atChange()
    #expect(model.step == .changePassword(name: "Carol"))
    for (error, problem) in [
      (AppError.validation("Wrong password"), Problem.passwordNotChanged("Wrong password")), (.unreachable, .unreachable), (.forbidden, .passwordNotChanged(nil)),
    ] {
      fake.set { $0.changeError = error }
      model.changePassword(current: "x", new: "new")
      await settle(model)
      #expect(model.problem == problem)
    }
    fake.set { $0.changeError = nil }
    model.changePassword(current: "pw", new: "new")
    await settle(model)
    #expect(fake.calls.last == "change pw new" && model.passwordChanged)
    _ = try login(model)
  }

  @Test func leavingTheChangeGivesTheTokenBack() async throws {
    let model = await atChange()
    #expect(model.back())
    _ = try login(model)
    await settle(model)
    #expect(fake.calls == ["forget"])
  }

  // MARK: Demo

  @Test func theDemoSignsInAtOnceOrSaysItCannot() async {
    fake.set { [https] in $0.found = .found(https) }
    let model = model()
    model.demo()
    await settle(model)
    #expect(fake.calls == ["findDemo", "demo"] && model.problem == nil)
    fake.set { $0.result = .failed(.forbidden) }
    model.demo()
    await settle(model)
    #expect(model.problem == .demo)
    fake.set { $0.found = .failed(.unreachable) }
    model.address = "x"
    model.demo()
    await settle(model)
    #expect(model.problem == .demo)
  }

  @Test func theDemoFinishesWhileTheFormChangesUnderItAndOnlyOnce() async {
    fake.set { [https] in
      $0.found = .found(https)
      $0.waits = true
    }
    let model = model()
    model.demo()
    for _ in 1...20 { await Task.yield() }
    #expect(model.busy == .demo)
    model.address = "typed meanwhile"
    model.demo()
    fake.set { $0.waits = false }
    await settle(model)
    #expect(fake.calls == ["findDemo", "demo"] && model.busy == nil)
  }

  // MARK: OAuth

  @Test func oauthOpensTheProvidersPageAndFinishesWithWhatComesBack() async {
    let model = await atLogin()
    model.oauth()
    await settle(model)
    #expect(model.page == "https://idp.test/x" && model.busy == nil)
    model.oauthAnswered(ours)
    try? await Task.sleep(for: .milliseconds(30))
    #expect(fake.calls.last == "finishOAuth \(ours)" && model.page == nil && model.step == .address)
  }

  /// The sheet hands its answer to this app alone, or none: closing it ends the attempt.
  @Test func closingTheBrowserIsNoErrorAndEndsTheAttempt() async {
    let model = await atLogin()
    model.oauth()
    await settle(model)
    model.oauthAnswered(nil)
    #expect(model.problem == nil && model.page == nil && fake.calls.last == "cancelOAuth")
  }

  @Test func whatAnotherAppSendsChangesNothingNeitherTheAttemptNorTheForm() async {
    let model = await atLogin()
    fake.set { $0.waits = true }
    model.password("pw")
    for _ in 1...20 { await Task.yield() }
    for callback in ["app.immich:///oauth-callback?code=c&state=x", "app.immich:///oauth-callback", ""] {
      model.oauthAnswered(callback)
      try? await Task.sleep(for: .milliseconds(10))
      #expect(model.busy == .password, "nor what is under way")
    }
    #expect(fake.calls == ["password https://photos.test  pw"])
    fake.set { $0.waits = false }
    await settle(model)
  }

  @Test func leavingOrHavingNoBrowserEndsTheAttempt() async {
    let model = await atLogin()
    model.oauth()
    await settle(model)
    model.back()
    #expect(model.page == nil && fake.calls.last == "cancelOAuth")
    let second = await atLogin()
    second.oauth()
    await settle(second)
    second.noBrowser()
    #expect(second.problem == .noBrowser && second.page == nil && fake.calls.last == "cancelOAuth")
  }

  @Test func whatWentWrongWithOAuthIsSaid() async {
    let model = await atLogin()
    for (start, problem) in [
      (OAuthStart.disabled, Problem.oauthOff), (.failed(.unreachable), .unreachable), (.failed(.forbidden), .oauthUnreachable),
    ] {
      fake.set { $0.oauth = start }
      model.oauth()
      await settle(model)
      #expect(model.problem == problem)
    }
    fake.set {
      $0.oauth = .ready("https://idp.test/x")
      $0.result = .failed(.validation("Not today"))
    }
    model.oauth()
    await settle(model)
    model.oauthAnswered(ours)
    try? await Task.sleep(for: .milliseconds(30))
    #expect(model.problem == .oauth("Not today"))
    model.oauth()
    await settle(model)
    fake.set { $0.result = .cancelled }
    model.oauthAnswered(ours)
    try? await Task.sleep(for: .milliseconds(30))
    #expect(model.problem == nil)
  }

  @Test func nothingOfAProxysPasswordIsSavedOrShown() async throws {
    let model = model()
    func savedText() throws -> String { String(decoding: try JSONEncoder().encode(saved), as: UTF8.self) }
    model.address = "http://me:hunter2@nas.local/photos"
    #expect(try !savedText().contains("hunter2") && !savedText().contains("me:"))
    fake.set { $0.secrets = true }
    model.find()
    await settle(model)
    #expect(!"\(String(describing: model.question))".contains("hunter2"))
    for typing in ["http://me:hunter2", "http://me:hunter2@", "https:///me:hunter2@nas"] {
      model.address = typing
      #expect(try !savedText().contains("hunter2"), "\(typing)")
    }
    model.address = "http://me:hunter2@nas.local"
    model.find()
    await settle(model)
    model.answer(true)
    await settle(model)
    #expect(try !savedText().contains("hunter2"), "nor with the warning that was answered")
  }

  // MARK: Whose data

  private func atSameServer() async -> ConnectModel {
    let model = await atLogin()
    fake.set { $0.result = .sameServer(PendingAccount(address: "https://photos.test", user: "Alice")) }
    model.password("pw")
    await settle(model)
    fake.set { $0.calls = [] }
    return model
  }

  @Test(arguments: [true, false])
  func theUserSaysWhetherItIsTheSameServer(_ same: Bool) async {
    let model = await atSameServer()
    #expect(model.question == .sameServer(address: "https://photos.test", user: "Alice"))
    model.answer(same)
    await settle(model)
    #expect(fake.calls == ["sameServer https://photos.test \(same)"] && model.step == .address)
  }

  @Test func closingTheQuestionIsNoAnswer() async throws {
    let model = await atSameServer()
    model.dismiss()
    await settle(model)
    #expect(fake.calls == ["forgetAccount"] && model.question == nil)
    _ = try login(model)
    model.answer(true)
    await settle(model)
    #expect(fake.calls == ["forgetAccount"], "and it cannot be given any more")
  }

  @Test func aServerWhoseProxyPasswordWasLostWithTheProcessIsAskedForAgain() throws {
    let text = #"{"endpoint":"http://nas/api","address":"http://nas","isPlainHTTP":true,"facts":{},"hasUserInfo":true}"#
    saved.address = "http://nas"
    saved.server = try JSONDecoder().decode(FoundServer.self, from: Data(text.utf8))
    #expect(model().step == .address)
  }
}
