import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UniformTypeIdentifiers

/// What the settings work on.
public struct SettingsTools: Sendable {
  public let connection: any ConnectionSettings
  public let log: any LogSettings
  public let app: AppSettingsPort
  public let pictures: PictureCaches?
  /// Nil where the system has none to ask for.
  public var notifications: NotificationAccess?
  /// Shown only while somebody is signed in.
  public var sync: SyncTools?
  /// The server makes small copies of videos for mobile data.
  public var offersDataSaver = false
  /// The addresses of the session's server; shown only while somebody is signed in.
  public var addresses: (any ServerAddresses)?
  /// Nil where the name of the Wi-Fi cannot be had at all.
  public var wifi: WifiAccess?
  /// The address in use and how it answers.
  public var link: LiveValue<ServerLink?>?

  public init(connection: any ConnectionSettings, log: any LogSettings, app: AppSettingsPort, pictures: PictureCaches? = nil) {
    self.connection = connection
    self.log = log
    self.app = app
    self.pictures = pictures
  }
}

/// The pages of the settings' first level, in their order.
enum SettingsSection: String, CaseIterable, Identifiable {
  case preferences, grid, viewer, language, notifications, syncStatus, networking, advanced, whatsNew, logs

  var id: Self { self }

  var route: Route {
    switch self {
    case .preferences: .preferenceSettings
    case .grid: .gridSettings
    case .viewer: .viewerSettings
    case .language: .languageSettings
    case .notifications: .notificationSettings
    case .syncStatus: .syncStatus
    case .networking: .networkingSettings
    case .advanced: .advancedSettings
    case .whatsNew: .whatsNew
    case .logs: .logs
    }
  }

  /// Sync status needs a session; the rest is reachable before sign-in.
  static func shown(_ tools: SettingsTools, isSignedIn: Bool) -> [SettingsSection] {
    allCases.filter { section in
      switch section {
      case .notifications: tools.notifications != nil
      case .syncStatus: isSignedIn && tools.sync != nil
      case .networking: isSignedIn && tools.addresses != nil
      default: true
      }
    }
  }

  var symbol: String {
    switch self {
    case .preferences: "paintbrush"
    case .grid: "square.grid.3x3"
    case .viewer: "photo"
    case .language: "globe"
    case .notifications: "bell"
    case .syncStatus: "arrow.triangle.2.circlepath"
    case .networking: "wifi"
    case .advanced: "wrench.and.screwdriver"
    case .whatsNew: "sparkles"
    case .logs: "doc.text"
    }
  }

  var title: StringKey {
    switch self {
    case .preferences: S.preferences_settings_title
    case .grid: S.asset_list_settings_title
    case .viewer: S.asset_viewer_settings_title_ios
    case .language: S.language
    case .notifications: S.notifications
    case .syncStatus: S.sync_status
    case .networking: S.networking_settings
    case .advanced: S.advanced
    case .whatsNew: S.whats_new
    case .logs: S.logs
    }
  }

  var text: StringKey? {
    switch self {
    case .preferences: S.preferences_settings_subtitle
    case .grid: S.asset_list_settings_subtitle
    case .viewer: S.asset_viewer_settings_subtitle
    case .language: S.setting_languages_subtitle
    case .notifications: S.setting_notifications_subtitle
    case .syncStatus: S.sync_status_subtitle
    case .networking: S.networking_subtitle
    case .whatsNew: S.whats_new_settings_subtitle
    case .advanced, .logs: nil
    }
  }

  /// As the tests and the drive find a row.
  var identifier: String {
    switch self {
    case .preferences: "preferences"
    case .grid: "grid"
    case .viewer: "viewer"
    case .language: "language"
    case .notifications: "notifications"
    case .syncStatus: "sync-status"
    case .networking: "networking"
    case .advanced: "advanced"
    case .whatsNew: "whats-new"
    case .logs: "logs"
    }
  }
}

/// Reachable before sign-in. Each slice adds its own page. `server` is the one in use or about to be. A list of pages on a
/// phone; on a wide window the list beside the page.
public struct SettingsScreen: View {
  private let tools: SettingsTools
  private let server: String
  private let language: AppLanguage
  private let hasSpaces: Bool
  private let bar: (@MainActor () -> AnyView)?
  private let isSignedIn: Bool
  private let done: () -> Void
  @State private var path: [Route]
  /// Of the two panes: the page beside the list, and what was opened from it.
  @State private var chosen: Route?
  @State private var deeper: [Route]
  @Environment(\.strings) private var tr
  @Environment(\.horizontalSizeClass) private var width

  /// `hasSpaces`: the server has them, so there is something to choose about them. `bar`: the page that arranges the bar, while
  /// somebody is signed in.
  public init(
    _ tools: SettingsTools, server: String, language: AppLanguage, hasSpaces: Bool = false, bar: (@MainActor () -> AnyView)? = nil,
    isSignedIn: Bool = false, path: [Route] = [], done: @escaping () -> Void
  ) {
    self.tools = tools
    self.server = server
    self.language = language
    self.hasSpaces = hasSpaces
    self.bar = bar
    self.isSignedIn = isSignedIn
    self.done = done
    _path = State(initialValue: path)
    _chosen = State(initialValue: path.first ?? SettingsSection.preferences.route)
    _deeper = State(initialValue: Array(path.dropFirst()))
  }

  private var sections: [SettingsSection] { SettingsSection.shown(tools, isSignedIn: isSignedIn) }

  public var body: some View {
    Group { if width == .regular { twoPanes } else { onePane } }
      // A form-sized sheet on an iPad is compact, and would never show two panes.
      .presentationSizing(.page)
  }

  private var onePane: some View {
    NavigationStack(path: $path) {
      List {
        ForEach(sections) { section in
          NavigationLink(value: section.route) { label(section) }.accessibilityIdentifier(section.identifier)
        }
      }
      .formWidth()
      .pageColor()
      .navigationTitle(tr(S.settings))
      .inlineTitle()
      .toolbar { doneButton }
      .navigationDestination(for: Route.self, destination: page)
    }
  }

  private var twoPanes: some View {
    NavigationSplitView {
      List(selection: $chosen) {
        ForEach(sections) { section in label(section).tag(section.route).accessibilityIdentifier(section.identifier) }
      }
      .navigationTitle(tr(S.settings))
      .toolbar { doneButton }
    } detail: {
      NavigationStack(path: $deeper) {
        page(chosen ?? SettingsSection.preferences.route).navigationDestination(for: Route.self, destination: page)
      }
      // Another page starts at its top.
      .id(chosen)
    }
    .navigationSplitViewStyle(.balanced)
    .onChange(of: chosen) { deeper = [] }
  }

  private var doneButton: some ToolbarContent {
    ToolbarItem(placement: .confirmationAction) {
      Button(tr(S.done), systemImage: "checkmark", role: .confirm, action: done).accessibilityIdentifier("settings-done")
    }
  }

  @ViewBuilder private func page(_ route: Route) -> some View {
    switch route {
    case .preferenceSettings: PreferencesScreen(tools.app, bar: bar)
    case .gridSettings: GridScreen(tools.app, hasSpaces: hasSpaces)
    case .viewerSettings: ViewerScreen(tools.app, offersDataSaver: tools.offersDataSaver)
    case .languageSettings: LanguageScreen(language: language)
    case .notificationSettings: if let notifications = tools.notifications { NotificationScreen(notifications, settings: tools.app) }
    // Gone with the session, as the row is.
    case .syncStatus: if isSignedIn, let sync = tools.sync { SyncStatusScreen(sync, onReset: done) }
    case .advancedSettings: AdvancedScreen(tools: tools, server: server)
    // Gone with the session, as the row is.
    case .networkingSettings:
      if isSignedIn, let addresses = tools.addresses {
        NetworkingScreen(addresses: addresses, wifi: tools.wifi, link: tools.link, connection: tools.connection)
      }
    case .pictureCacheSettings: if let pictures = tools.pictures { PictureCacheScreen(tools.app, caches: pictures) }
    case let .headerSettings(origin): HeadersScreen(connection: tools.connection, origin: origin)
    case .whatsNew: WhatsNewScreen()
    case .logs: LogsScreen(log: tools.log)
    default: EmptyView()
    }
  }

  private func label(_ section: SettingsSection) -> some View {
    Label {
      VStack(alignment: .leading) {
        Text(tr(section.title))
        if let text = section.text { Text(tr(text)).font(.footnote).foregroundStyle(.secondary) }
      }
    } icon: {
      Image(systemName: section.symbol)
    }
  }
}


/// Level of the log, and how this device reaches a server.
struct AdvancedScreen: View {
  private enum Message { case imported, invalid, removed, failed }

  let tools: SettingsTools
  @State private var server: String
  @State private var level: LogLevel
  @State private var headers: [String: [CustomHeader]]
  @State private var certificate: ClientCertificate?
  @State private var isChoosing = false
  @State private var file: Data?
  @State private var password = ""
  @State private var message: Message?
  @State private var isAskingToClear = false
  @State private var isClearing = false
  /// Bytes the last clearing freed.
  @State private var cleared: Int?
  @Environment(\.strings) private var tr
  @Environment(\.locale) private var locale

  init(tools: SettingsTools, server: String) {
    self.tools = tools
    _server = State(initialValue: server)
    _level = State(initialValue: tools.log.level.value)
    _headers = State(initialValue: tools.connection.headers.value)
    _certificate = State(initialValue: tools.connection.certificate.value)
  }

  private var origin: String? { tools.connection.originOf(server) }

  var body: some View {
    Form {
      Section {
        Picker(tr(S.advanced_settings_log_level_title, ["level": .text(level.name)]), selection: $level) {
          ForEach(LogLevel.allCases, id: \.self) { Text($0.name).tag($0) }
        }
        .pickerStyle(.inline)
      }
      Section {
        PlainField(tr(S.login_form_endpoint_url), text: $server, content: .address, prompt: tr(S.login_form_endpoint_hint))
          .accessibilityIdentifier("for-server")
        if !server.isEmpty, origin == nil { Notice(tr(S.login_form_err_invalid_url), .problem) }
      } header: {
        Text(tr(S.login_form_endpoint_url))
      } footer: {
        Text(tr(S.settings_server_only))
      }
      Section {
        NavigationLink(value: Route.headerSettings(origin: origin ?? "")) {
          LabeledContent(tr(S.headers_settings_tile_title), value: headers[origin ?? ""].map { "\($0.count)" } ?? "")
        }
        .disabled(origin == nil)
        .accessibilityIdentifier("headers")
      }
      certificateSection
      AdvancedSwitches(tools.app)
      if tools.pictures != nil {
        Section {
          NavigationLink(value: Route.pictureCacheSettings) {
            VStack(alignment: .leading) {
              Text(tr(S.picture_cache_title))
              Text(tr(S.picture_cache_subtitle)).font(.footnote).foregroundStyle(.secondary)
            }
          }
          .accessibilityIdentifier("picture-cache")
          Button(tr(S.advanced_settings_clear_image_cache), systemImage: "trash") { isAskingToClear = true }
            .disabled(isClearing)
            .accessibilityIdentifier("clear-image-cache")
          if let cleared {
            Notice(tr(S.advanced_settings_clear_image_cache_success, ["size": .text(PictureSize.text(cleared, locale))]), .note)
          }
        }
      }
    }
    .confirmationDialog(tr(S.advanced_settings_clear_image_cache), isPresented: $isAskingToClear, titleVisibility: .visible) {
      Button(tr(S.confirm), role: .destructive, action: clearImages)
      Button(tr(S.cancel), role: .cancel) {}
    } message: {
      Text(tr(S.clear_image_cache_confirmation))
    }
    .formWidth()
    .pageColor()
    .navigationTitle(tr(S.advanced))
    .inlineTitle()
    .onChange(of: level) { Task { try? await tools.log.chooseLevel(level) } }
    .task { for await now in tools.connection.headers.values() { headers = now } }
    .task { for await now in tools.connection.certificate.values() { certificate = now } }
    .fileImporter(isPresented: $isChoosing, allowedContentTypes: [.pkcs12]) { result in
      password = ""
      file = (try? result.get()).flatMap(Self.read)
      if file == nil { message = .invalid }
    }
    .alert(tr(S.client_cert_password_title), isPresented: Binding { file != nil } set: { if !$0 { file = nil } }, presenting: file) { file in
      SecureField(tr(S.password), text: $password)
      Button(tr(S.confirm)) { importFile(file) }
      Button(tr(S.cancel), role: .cancel) {}
    } message: { _ in
      Text(tr(S.client_cert_password_message))
    }
  }

  private var certificateSection: some View {
    Section(tr(S.client_cert_title_ios)) {
      if let certificate {
        VStack(alignment: .leading) {
          Text(certificate.name)
          Text(certificate.origin).font(.footnote).foregroundStyle(.secondary)
        }
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("certificate")
      }
      Button(tr(S.client_cert_import)) { isChoosing = true }
        .disabled(origin == nil)
        .accessibilityIdentifier("import")
      Button(tr(S.remove), role: .destructive, action: remove)
        .disabled(certificate == nil)
        .accessibilityIdentifier("remove")
      switch message {
      case .imported: Notice(tr(S.client_cert_import_success_msg), .note)
      case .invalid: Notice(tr(S.client_cert_invalid_msg), .problem)
      case .removed: Notice(tr(S.client_cert_remove_msg), .note)
      case .failed: Notice(tr(S.connect_sign_in_not_saved), .problem)
      case nil: EmptyView()
      }
    }
  }

  private nonisolated static let largest = 1_000_000

  private nonisolated static func read(_ url: URL) -> Data? {
    let scoped = url.startAccessingSecurityScopedResource()
    defer { if scoped { url.stopAccessingSecurityScopedResource() } }
    guard let handle = try? FileHandle(forReadingFrom: url) else { return nil }
    defer { try? handle.close() }
    return try? handle.read(upToCount: largest)
  }

  private func importFile(_ file: Data) {
    guard let origin else { return }
    let given = password
    password = ""
    Task {
      do {
        message = try await tools.connection.importCertificate(origin, pkcs12: file, password: given) ? .imported : .invalid
      } catch {
        message = .failed
      }
    }
  }

  private func clearImages() {
    guard let pictures = tools.pictures else { return }
    isClearing = true
    Task {
      cleared = await pictures.clearNow()
      isClearing = false
    }
  }

  private func remove() {
    Task {
      do {
        try await tools.connection.removeCertificate()
        message = .removed
      } catch {
        message = .failed
      }
    }
  }
}

extension LogLevel {
  /// Not translated, as in the other apps.
  var name: String { ["Debug", "Info", "Warning", "Error"][rawValue] }
}

/// Nil when a header can be sent.
enum HeaderProblem: Hashable, Sendable {
  case empty, invalid

  private static let token = Set("!#$%&'*+.^_`|~-0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz".utf8)

  /// Both parts empty is a row not filled in, which is left out.
  init?(_ header: CustomHeader) {
    let name = header.name.trimmingCharacters(in: .whitespacesAndNewlines), value = header.value.trimmingCharacters(in: .whitespacesAndNewlines)
    if name.isEmpty, value.isEmpty { return nil }
    if name.isEmpty || value.isEmpty {
      self = .empty
    } else if !name.utf8.allSatisfy(Self.token.contains) || !value.unicodeScalars.allSatisfy({ ("\u{20}"..."\u{7E}").contains($0) || $0 == "\t" }) {
      self = .invalid
    } else {
      return nil
    }
  }

  /// What is kept: trimmed, complete, the last of a repeated name.
  static func cleaned(_ headers: [CustomHeader]) -> [CustomHeader] {
    var kept: [CustomHeader] = []
    for header in headers {
      let name = header.name.trimmingCharacters(in: .whitespacesAndNewlines), value = header.value.trimmingCharacters(in: .whitespacesAndNewlines)
      guard !name.isEmpty, !value.isEmpty else { continue }
      if let at = kept.firstIndex(where: { $0.name.lowercased() == name.lowercased() }) {
        kept[at] = CustomHeader(name, value)
      } else {
        kept.append(CustomHeader(name, value))
      }
    }
    return kept
  }
}

struct HeadersScreen: View {
  private struct Row: Identifiable {
    let id = UUID()
    var header: CustomHeader
  }

  let connection: any ConnectionSettings
  let origin: String
  @State private var rows: [Row]
  @State private var failed = false
  @Environment(\.strings) private var tr
  @Environment(\.dismiss) private var dismiss
  @Environment(\.scenePhase) private var phase

  init(connection: any ConnectionSettings, origin: String) {
    self.connection = connection
    self.origin = origin
    let kept = connection.headers.value[origin] ?? []
    _rows = State(initialValue: (kept.isEmpty ? [CustomHeader("", "")] : kept).map { Row(header: $0) })
  }

  var body: some View {
    Form {
      Section { Text(origin).font(.headline).environment(\.layoutDirection, .leftToRight) } footer: { Text(tr(S.settings_server_only)) }
      ForEach($rows) { $row in
        Section {
          PlainField(tr(S.header_settings_header_name_input), text: $row.header.name, content: .text, prompt: tr(S.header_settings_header_name_input))
          PlainField(tr(S.header_settings_header_value_input), text: $row.header.value, content: .text, prompt: tr(S.header_settings_header_value_input))
          switch HeaderProblem(row.header) {
          case .empty: Notice(tr(S.header_settings_field_validator_msg), .problem)
          case .invalid: Notice(tr(S.settings_header_invalid), .problem)
          case nil: EmptyView()
          }
          Button(tr(S.remove), role: .destructive) { rows.removeAll { $0.id == row.id } }
        }
      }
      Section {
        Button(tr(S.header_settings_add_header_tip), systemImage: "plus") { rows.append(Row(header: CustomHeader("", ""))) }
        if failed { Notice(tr(S.connect_sign_in_not_saved), .problem) }
      }
    }
    .formWidth()
    .pageColor()
    // The values are secrets, and the system keeps a picture of what is on the screen when the app leaves it.
    .opacity(phase == .active ? 1 : 0)
    .navigationTitle(tr(S.headers_settings_tile_title))
    .inlineTitle()
    .toolbar {
      ToolbarItem(placement: .confirmationAction) {
        Button(tr(S.save), role: .confirm, action: save)
          .disabled(rows.contains { HeaderProblem($0.header) != nil })
          .accessibilityIdentifier("save")
      }
    }
  }

  private func save() {
    Task {
      do {
        try await connection.setHeaders(origin, HeaderProblem.cleaned(rows.map(\.header)))
        dismiss()
      } catch {
        failed = true
      }
    }
  }
}
