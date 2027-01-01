import CoreAPI
import CoreModel
import CoreREST
import Foundation
import Observation

/// What the user is asked before going on.
public enum Question: Hashable, Sendable {
  case plainHTTP(server: String)
  case redirect(from: String, to: String)
  /// `user` signed in at another address before.
  case sameServer(address: String, user: String)
}

public enum Problem: Hashable, Sendable {
  case find(FindResult.Reason)
  case emptyAddress
  /// The server refused, in its own wording.
  case refused(String?)
  case unreachable
  case localNetwork
  case wrongPassword
  case demo
  case oauthOff
  case oauthUnreachable
  case oauth(String?)
  case noBrowser
  case notSaved
  case passwordNotChanged(String?)
}

extension Problem {
  /// In the server's wording.
  var isServersWord: Bool {
    switch self {
    case .refused(_?), .oauth(_?), .passwordNotChanged(_?): true
    default: false
    }
  }
}

public enum Busy: Hashable, Sendable { case find, password, oauth, demo, changePassword }
public enum InvalidEmail: Hashable, Sendable { case leadingSpace, trailingSpace, noEmail }

public enum Step: Hashable, Sendable {
  case address
  case login(Login)
  case changePassword(name: String)

  public struct Login: Hashable, Sendable {
    public var address: String
    public var password: Bool
    /// The server's own wording for its button; nil without OAuth.
    public var oauth: String?
    public var message: String?
    public var mismatch: VersionMismatch?
    /// The server did not say how it signs in.
    public var unknown: Bool
  }
}

/// The sign-in form. Address, e-mail and step survive the process; no password does, neither the user's nor a proxy's.
@MainActor @Observable
public final class ConnectModel {
  /// What is written when the process may end.
  public struct Saved: Codable, Hashable, Sendable {
    public var address: String?
    public var email: String?
    public var server: FoundServer?
    public init() {}
  }

  public var address: String {
    didSet {
      guard address != oldValue else { return }
      let clean = SignInAddress.withoutPassword(address)
      edited { $0.address = clean }
      kept?.change { $0.signInAddress = clean.isEmpty ? nil : clean }
    }
  }
  public var email: String { didSet { if email != oldValue { edited { $0.email = email } } } }
  public private(set) var step = Step.address
  public private(set) var busy: Busy?
  public private(set) var problem: Problem?
  public private(set) var question: Question?
  public private(set) var passwordChanged = false
  /// The identity provider's page, while one is to be open.
  public private(set) var page: String?

  @ObservationIgnored private var saved: Saved
  @ObservationIgnored private let onSave: (Saved) -> Void
  /// Where the typed address outlives the scene's state.
  @ObservationIgnored private let kept: AppSettingsPort?
  @ObservationIgnored private let signIn: any SignIn
  @ObservationIgnored private let speaks: SpokenVersions
  @ObservationIgnored private var server: FoundServer?
  @ObservationIgnored private var pending: PendingPassword?
  @ObservationIgnored private var account: PendingAccount?
  @ObservationIgnored private var work: Task<Void, Never>?
  /// While the page says that the local network is not allowed: goes on by itself when it is.
  @ObservationIgnored private var untilAllowed: Task<Void, Never>?
  /// The address whose warning was answered, and the network it was answered on: on another one another machine may have it.
  @ObservationIgnored private var allowedPlain: (address: String, place: String)?
  @ObservationIgnored private var whenAllowed: (() -> Void)?

  /// `speaks` is for the warning.
  /// `kept` keeps the address typed across starts that lose `saved`, as one after the app was closed from the switcher.
  public init(
    _ signIn: any SignIn, speaks: SpokenVersions, saved: Saved = Saved(), kept: AppSettingsPort? = nil,
    onSave: @escaping (Saved) -> Void = { _ in }
  ) {
    self.signIn = signIn
    self.speaks = speaks
    self.saved = saved
    self.onSave = onSave
    self.kept = kept
    address = saved.address ?? kept?.value.signInAddress ?? signIn.lastServer ?? ""
    email = saved.email ?? ""
    server = saved.server.flatMap { $0.isIncomplete ? nil : $0 }
    if let server { step = .login(login(server)) }
  }

  private func edited(_ change: (inout Saved) -> Void) {
    problem = nil
    untilAllowed?.cancel()
    save(change)
  }

  private func save(_ change: (inout Saved) -> Void) {
    change(&saved)
    onSave(saved)
  }

  public var emailError: InvalidEmail? { Self.emailError(email) }

  /// Of the server found.
  public var serverAddress: String? { server?.address }

  nonisolated static func emailError(_ email: String) -> InvalidEmail? {
    if email.isEmpty { return nil }
    if email.hasSuffix(" ") { return .trailingSpace }
    if email.hasPrefix(" ") { return .leadingSpace }
    return email.contains(" ") || !email.contains("@") ? .noEmail : nil
  }

  // MARK: What the user does

  public func find() {
    let text = address
    guard !text.trimmingCharacters(in: .whitespaces).isEmpty else { return problem = .emptyAddress }
    start(.find) { [self] in
      guard signIn.isAddress(text) else { return problem = .find(.invalidAddress) }
      if signIn.exposesSecrets(text), !isAllowed(text) {
        return ask(.plainHTTP(server: SignInAddress.withoutPassword(text))) { [self] in
          allow(text)
          find()
        }
      }
      let found = try await signIn.find(text)
      try Task.checkCancellation()
      switch found {
      case let .found(server): show(server)
      case let .redirects(from, to): ask(.redirect(from: from, to: to))
      case let .failed(reason):
        problem = .find(reason)
        if reason == .localNetwork { findWhenAllowed(text) }
      }
    }
  }

  private func findWhenAllowed(_ text: String) {
    untilAllowed = Task { [weak self, signIn] in
      guard await signIn.localNetworkOpened(text), let self, !Task.isCancelled, problem == .find(.localNetwork), address == text else { return }
      find()
    }
  }

  public func password(_ password: String) {
    guard let server, emailError == nil else { return }
    let email = email
    overHTTP(server) { [self] in
      start(.password) { [self] in try settle(await signIn.withPassword(server, email, password), refused: .wrongPassword) }
    }
  }

  public func demo() {
    start(.demo) { [self] in
      guard case let .found(server) = try await signIn.findDemo() else { return problem = .demo }
      let result = try await signIn.withDemo(server)
      switch result {
      case .signedIn, .sameServer: try settle(result, refused: .demo)
      default: problem = .demo
      }
    }
  }

  public func oauth() {
    guard let server else { return }
    overHTTP(server) { [self] in
      start(.oauth) { [self] in
        let started = try await signIn.startOAuth(server)
        if Task.isCancelled { return signIn.cancelOAuth() }
        switch started {
        case let .ready(url): page = url
        case .disabled: problem = .oauthOff
        case let .failed(error): problem = silence(error) ?? .oauthUnreachable
        }
      }
    }
  }

  /// `callback` is nil when the browser was closed. An answer that is not ours, whoever sent it, changes nothing.
  public func oauthAnswered(_ callback: String?) {
    page = nil
    guard let callback else { return signIn.cancelOAuth() }
    Task {
      guard let result = try? await signIn.finishOAuth(callback) else { return }
      if case .notOurs = result { return }
      work?.cancel()
      busy = nil
      problem = nil
      finish(result, refused: .oauth(nil))
    }
  }

  public func noBrowser() {
    page = nil
    signIn.cancelOAuth()
    problem = .noBrowser
  }

  /// Reads how the server signs in, if that failed.
  public func retryOptions() {
    guard let server else { return }
    start(.find) { [self] in
      let refreshed = try await signIn.refresh(server)
      try Task.checkCancellation()
      show(refreshed)
    }
  }

  public func changePassword(current: String, new: String) {
    guard let pending else { return }
    start(.changePassword) { [self] in
      let error = try await signIn.changePassword(pending, current: current, new: new)
      try Task.checkCancellation()
      if let error {
        if case let .validation(text) = error { return problem = .passwordNotChanged(text) }
        return problem = silence(error) ?? .passwordNotChanged(nil)
      }
      self.pending = nil
      step = server.map { .login(login($0)) } ?? .address
      passwordChanged = true
    }
  }

  /// False on the first step.
  @discardableResult
  public func back() -> Bool {
    work?.cancel()
    untilAllowed?.cancel()
    switch step {
    case .address: return false
    case .login:
      server = nil
      save { $0.server = nil }
      page = nil
      signIn.cancelOAuth()
      step = .address
      passwordChanged = false
    case .changePassword:
      if let given = pending { Task { [signIn] in await signIn.forget(given) } }
      pending = nil
      step = server.map { .login(login($0)) } ?? .address
    }
    busy = nil
    problem = nil
    return true
  }

  public func answer(_ yes: Bool) {
    guard let question else { return }
    let then = whenAllowed
    self.question = nil
    whenAllowed = nil
    switch question {
    case .sameServer:
      guard let given = account else { return }
      account = nil
      start(.password) { [self] in try settle(await signIn.answerSameServer(given, yes), refused: .notSaved) }
    case .plainHTTP: if yes { then?() }
    case let .redirect(_, to):
      guard yes else { return }
      address = to
      find()
    }
  }

  /// Neither yes nor no.
  public func dismiss() {
    question = nil
    whenAllowed = nil
    if let given = account { Task { [signIn] in await signIn.forget(given) } }
    account = nil
  }

  // MARK: What comes of it

  private func overHTTP(_ server: FoundServer, _ then: @escaping () -> Void) {
    guard server.isExposed, !isAllowed(server.address) else { return then() }
    ask(.plainHTTP(server: server.address)) { [self] in
      allow(server.address)
      then()
    }
  }

  private func allow(_ address: String) { allowedPlain = (address, signIn.place) }

  private func isAllowed(_ address: String) -> Bool { allowedPlain.map { $0 == (address, signIn.place) } ?? false }

  private func ask(_ question: Question, _ then: (() -> Void)? = nil) {
    whenAllowed = then
    self.question = question
  }

  private func show(_ found: FoundServer) {
    server = found
    save { $0.server = found }
    step = .login(login(found))
    passwordChanged = false
  }

  private func login(_ server: FoundServer) -> Step.Login {
    let features = server.facts.features, config = server.facts.config
    func text(_ text: String?) -> String? { text.flatMap { $0.isEmpty ? nil : $0 } }
    return Step.Login(
      address: server.address,
      // Not read is not off: a password can always be tried.
      password: features?.passwordLogin ?? true,
      oauth: features?.oauth == true ? text(config?.shownOAuthButton) ?? "OAuth" : nil,
      message: text(config?.shownLoginMessage),
      mismatch: server.facts.version.flatMap { VersionMismatch(server: $0, speaks: speaks) },
      unknown: features == nil
    )
  }

  /// Whoever left meanwhile is asked nothing more, and what would have waited for them is given back.
  private func settle(_ result: SignInResult, refused: Problem) throws {
    guard Task.isCancelled else { return finish(result, refused: refused) }
    switch result {
    case let .mustChangePassword(pending): Task { [signIn] in await signIn.forget(pending) }
    case let .sameServer(pending): Task { [signIn] in await signIn.forget(pending) }
    default: break
    }
    throw CancellationError()
  }

  private func finish(_ result: SignInResult, refused: Problem) {
    // Only one can wait; the token of the other is given back.
    if let given = account { Task { [signIn] in await signIn.forget(given) } }
    if let given = pending { Task { [signIn] in await signIn.forget(given) } }
    (account, pending) = (nil, nil)
    switch result {
    case .signedIn: reset()
    case .cancelled, .notOurs: break
    case let .sameServer(pending):
      account = pending
      ask(.sameServer(address: pending.address, user: pending.user))
    case let .mustChangePassword(pending):
      self.pending = pending
      step = .changePassword(name: pending.name)
      passwordChanged = false
    case let .failed(error):
      switch error {
      case .unauthorized: problem = refused
      case let .validation(text): if case .oauth = refused { problem = .oauth(text) } else { problem = .refused(text) }
      case .bug: problem = .notSaved
      default: problem = silence(error) ?? refused
      }
    }
  }

  /// Nil when the server answered.
  private func silence(_ error: AppError) -> Problem? {
    switch error {
    case .offline, .unreachable: .unreachable
    case .localNetworkNotAllowed: .localNetwork
    default: nil
    }
  }

  /// Signed in: the next time this form is needed it starts over.
  private func reset() {
    server = nil
    pending = nil
    account = nil
    allowedPlain = nil
    address = SignInAddress.withoutPassword(address)
    email = ""
    saved = Saved()
    onSave(saved)
    kept?.change { $0.signInAddress = nil }
    step = .address
    busy = nil
    problem = nil
    question = nil
    passwordChanged = false
  }

  /// One thing at a time; a second tap does nothing.
  private func start(_ new: Busy, _ body: @escaping @MainActor () async throws -> Void) {
    guard busy == nil else { return }
    busy = new
    problem = nil
    untilAllowed?.cancel()
    work = Task {
      try? await body()
      if busy == new, !Task.isCancelled { busy = nil }
    }
  }
}
