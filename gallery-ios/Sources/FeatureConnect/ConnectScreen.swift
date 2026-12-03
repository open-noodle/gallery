import AuthenticationServices
import CoreREST
import GalleryStrings
import SwiftUI
import UIDesign

/// `expired` when the server ended the last session.
public struct ConnectFrame: Hashable, Sendable {
  public let appName: String
  public let version: String
  public let expired: Bool
  public init(appName: String, version: String, expired: Bool = false) {
    self.appName = appName
    self.version = version
    self.expired = expired
  }
}

public struct ConnectScreen: View {
  private let frame: ConnectFrame
  private let model: ConnectModel
  private let openSettings: () -> Void
  @Environment(\.strings) private var tr
  @Environment(\.webAuthenticationSession) private var browser

  public init(_ frame: ConnectFrame, _ model: ConnectModel, openSettings: @escaping () -> Void) {
    self.frame = frame
    self.model = model
    self.openSettings = openSettings
  }

  private enum Page: Hashable { case login, changePassword }

  /// The pages the step implies; going back is a step back.
  private var pages: [Page] {
    switch model.step {
    case .address: []
    case .login: [.login]
    case .changePassword: [.login, .changePassword]
    }
  }

  private var path: Binding<[Page]> { Binding { pages } set: { if $0.count < pages.count { model.back() } } }

  public var body: some View {
    NavigationStack(path: path) {
      AddressPage(frame: frame, model: model, openSettings: openSettings)
        .navigationDestination(for: Page.self) { page in
          switch page {
          case .login: LoginPage(frame: frame, model: model)
          case .changePassword: ChangePasswordPage(model: model)
          }
        }
    }
    .modifier(Questions(model: model))
    .task(id: model.page) {
      guard let page = model.page else { return }
      await open(page)
    }
  }

  private func open(_ page: String) async {
    guard let url = URL(string: page) else { return model.noBrowser() }
    do {
      let callback = try await browser.authenticate(using: url, callback: .customScheme(SignInAddress.callbackScheme), additionalHeaderFields: [:])
      model.oauthAnswered(callback.absoluteString)
    } catch let error as ASWebAuthenticationSessionError where error.code == .canceledLogin {
      model.oauthAnswered(nil)
    } catch is CancellationError {
      model.oauthAnswered(nil)
    } catch {
      model.noBrowser()
    }
  }
}

private struct AddressPage: View {
  let frame: ConnectFrame
  @Bindable var model: ConnectModel
  let openSettings: () -> Void
  @Environment(\.strings) private var tr

  var body: some View {
    Form {
      if frame.expired { Section { Notice(tr(S.connect_session_expired)) } }
      Section(tr(S.login_form_endpoint_url)) {
        PlainField(tr(S.login_form_endpoint_url), text: $model.address, content: .address, prompt: tr(S.login_form_endpoint_hint))
          .submitLabel(.go)
          .onSubmit(model.find)
          .accessibilityIdentifier("address")
        if let problem = model.problem { ProblemRow(problem, from: nil) }
      }
      Section {
        MainButton(tr(S.next), isBusy: model.busy == .find, action: model.find)
          .disabled(model.busy != nil)
          .accessibilityIdentifier("next")
      }
      Section {
        Button(tr(S.login_form_try_demo), action: model.demo)
          .disabled(model.busy != nil)
          .accessibilityIdentifier("demo")
        Button(tr(S.settings), action: openSettings).accessibilityIdentifier("settings")
      } footer: {
        Text("\(tr(S.server_info_box_app_version)) \(frame.version)")
      }
    }
    .formWidth()
    .pageColor()
    .navigationTitle(frame.appName)
  }
}

private struct LoginPage: View {
  let frame: ConnectFrame
  @Bindable var model: ConnectModel
  @State private var password = ""
  @FocusState private var onPassword: Bool
  @Environment(\.strings) private var tr

  private var login: Step.Login? { if case let .login(login) = model.step { login } else { nil } }

  var body: some View {
    Form {
      if let login {
        notices(login)
        if login.password { passwordFields(login) }
        if let oauth = login.oauth { oauthButton(oauth, login) }
        if !login.password, login.oauth == nil { Section { Text(tr(S.login_disabled)) } }
      }
    }
    .formWidth()
    .pageColor()
    .navigationTitle(tr(S.login))
    .inlineTitle()
  }

  @ViewBuilder private func notices(_ login: Step.Login) -> some View {
    Section {
      Text(login.address)
        .font(.headline)
        .environment(\.layoutDirection, .leftToRight)
        .accessibilityIdentifier("server")
      switch login.mismatch {
      case .appTooOld: Notice(tr(S.connect_app_too_old))
      case .serverTooOld: Notice(tr(S.connect_server_too_old))
      case nil: EmptyView()
      }
      if model.passwordChanged { Notice(tr(S.login_password_changed_success), .note) }
      if let message = login.message { Text(message).accessibilityLabel(Said.by(login.address, message)) }
      if login.unknown {
        Notice(tr(S.connect_sign_in_options_unknown))
        Button(tr(S.retry), action: model.retryOptions).disabled(model.busy != nil)
      }
      if !login.password, let problem = model.problem { ProblemRow(problem, from: login.address) }
    }
  }

  @ViewBuilder private func passwordFields(_ login: Step.Login) -> some View {
    Section(tr(S.email)) {
      PlainField(tr(S.email), text: $model.email, content: .email, prompt: tr(S.login_form_email_hint))
        .submitLabel(.next)
        .onSubmit { onPassword = true }
        .accessibilityIdentifier("email")
      if let error = emailError { Notice(error, .problem) }
    }
    Section(tr(S.password)) {
      PlainField(tr(S.password), text: $password, content: .password)
        .focused($onPassword)
        .submitLabel(.go)
        .onSubmit(submit)
        .accessibilityIdentifier("password")
      if let problem = model.problem { ProblemRow(problem, from: login.address) }
    }
    Section {
      MainButton(tr(S.login), isBusy: model.busy == .password, action: submit)
        .disabled(model.busy != nil || model.emailError != nil)
        .accessibilityIdentifier("login")
    }
  }

  private func submit() { model.password(password) }

  private var emailError: String? {
    switch model.emailError {
    case .trailingSpace: tr(S.login_form_err_trailing_whitespace)
    case .leadingSpace: tr(S.login_form_err_leading_whitespace)
    case .noEmail: tr(S.login_form_err_invalid_email)
    case nil: nil
    }
  }

  @ViewBuilder private func oauthButton(_ text: String, _ login: Step.Login) -> some View {
    Section {
      if login.password {
        Button(text, action: model.oauth).frame(maxWidth: .infinity).accessibilityLabel(Said.by(login.address, text))
      } else {
        MainButton(text, isBusy: model.busy == .oauth, action: model.oauth).accessibilityLabel(Said.by(login.address, text))
      }
    }
    .disabled(model.busy != nil)
    .accessibilityIdentifier("oauth")
  }
}

private struct ChangePasswordPage: View {
  let model: ConnectModel
  @State private var current = ""
  @State private var new = ""
  @State private var again = ""
  @Environment(\.strings) private var tr

  private var name: String { if case let .changePassword(name) = model.step { name } else { "" } }
  private var isReady: Bool { model.busy == nil && !new.isEmpty && again == new }

  var body: some View {
    Form {
      Section { Text(tr(S.change_password_form_description, ["name": .text(name)])) }
      Section(tr(S.password)) { PlainField(tr(S.password), text: $current, content: .password) }
      Section(tr(S.change_password_form_new_password)) {
        PlainField(tr(S.change_password_form_new_password), text: $new, content: .newPassword)
      }
      Section(tr(S.change_password_form_confirm_password)) {
        PlainField(tr(S.change_password_form_confirm_password), text: $again, content: .newPassword)
          .submitLabel(.go)
          .onSubmit(submit)
        if !again.isEmpty, again != new { Notice(tr(S.change_password_form_password_mismatch), .problem) }
        if let problem = model.problem { ProblemRow(problem, from: model.serverAddress) }
      }
      Section {
        MainButton(tr(S.change_password), isBusy: model.busy == .changePassword, action: submit).disabled(!isReady)
      }
    }
    .formWidth()
    .pageColor()
    .navigationTitle(tr(S.change_password))
    .inlineTitle()
  }

  private func submit() { if isReady { model.changePassword(current: current, new: new) } }
}

/// What a server says, aloud: after who says it, so that it passes for nothing of the app's or the system's.
enum Said {
  static func by(_ server: String?, _ text: String) -> String { server.map { "\($0): \(text)" } ?? text }
}

private struct ProblemRow: View {
  let problem: Problem
  let server: String?
  @Environment(\.strings) private var tr
  @Environment(\.openURL) private var openURL

  init(_ problem: Problem, from server: String?) {
    self.problem = problem
    self.server = server
  }

  var body: some View {
    Notice(text, .problem, aloud: problem.isServersWord ? Said.by(server, text) : nil).accessibilityIdentifier("problem")
    if problem == .localNetwork || problem == .find(.localNetwork) { OpenSettingsButton() }
  }

  private var text: String {
    switch problem {
    case .emptyAddress: tr(S.login_form_server_empty)
    case .find(.invalidAddress): tr(S.login_form_err_invalid_url)
    case .find(.unreachable), .unreachable: tr(S.login_form_server_error)
    case .find(.handshake): tr(S.connect_handshake)
    case .find(.notAServer): tr(S.connect_not_a_server)
    case .find(.localNetwork), .localNetwork: tr(S.connect_local_network)
    case let .refused(text): text ?? tr(S.login_form_failed_login)
    case .wrongPassword: tr(S.login_form_failed_login)
    case .demo: tr(S.login_form_failed_demo_login)
    case .oauthOff: tr(S.login_form_failed_get_oauth_server_disable)
    case .oauthUnreachable: tr(S.login_form_failed_get_oauth_server_config)
    case let .oauth(text): text ?? tr(S.connect_oauth_failed)
    case .noBrowser: tr(S.connect_no_browser)
    case .notSaved: tr(S.connect_sign_in_not_saved)
    case let .passwordNotChanged(text): text ?? tr(S.login_password_changed_error)
    }
  }
}

/// To this app's page in the Settings app, where the local network is allowed.
struct OpenSettingsButton: View {
  @Environment(\.strings) private var tr
  @Environment(\.openURL) private var openURL

  var body: some View {
    Button(tr(S.manage_media_access_settings)) {
      #if os(iOS)
        if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
      #endif
    }
  }
}

private struct Questions: ViewModifier {
  let model: ConnectModel
  @Environment(\.strings) private var tr

  private var isAsking: Binding<Bool> {
    Binding { model.question != nil } set: { if !$0, model.question != nil { model.dismiss() } }
  }

  func body(content: Content) -> some View {
    content.alert(title, isPresented: isAsking, presenting: model.question) { question in
      if case .sameServer = question {
        Button(tr(S.connect_same_server_yes)) { model.answer(true) }
        Button(tr(S.connect_same_server_no)) { model.answer(false) }
      } else {
        Button(tr(S.continue)) { model.answer(true) }
      }
      Button(tr(S.cancel), role: .cancel, action: model.dismiss)
    } message: { question in
      switch question {
      case let .plainHTTP(server): Text(tr(S.connect_http_warning, ["server": .text(server)]))
      case let .redirect(from, to): Text(tr(S.connect_redirect, ["from": .text(from), "to": .text(to)]))
      case let .sameServer(address, user): Text(tr(S.connect_same_server_text, ["user": .text(user), "address": .text(address)]))
      }
    }
  }

  private var title: String {
    switch model.question {
    case .plainHTTP: tr(S.connect_http_title)
    case .sameServer: tr(S.connect_same_server)
    case .redirect, nil: tr(S.warning)
    }
  }
}
