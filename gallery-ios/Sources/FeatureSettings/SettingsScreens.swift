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
  public init(connection: any ConnectionSettings, log: any LogSettings, app: AppSettingsPort, pictures: PictureCaches? = nil) {
    self.connection = connection
    self.log = log
    self.app = app
    self.pictures = pictures
  }
}

/// Reachable before sign-in. Each slice adds its own page. `server` is the one in use or about to be.
public struct SettingsScreen: View {
  private let tools: SettingsTools
  private let server: String
  private let language: AppLanguage
  private let hasSpaces: Bool
  private let hasBarChoice: Bool
  private let done: () -> Void
  @State private var path: [Route]
  @Environment(\.strings) private var tr

  /// `hasSpaces`: the server has them, so there is something to choose about them. `hasBarChoice`: the bar may show them or albums.
  public init(
    _ tools: SettingsTools, server: String, language: AppLanguage, hasSpaces: Bool = false, hasBarChoice: Bool = false,
    path: [Route] = [], done: @escaping () -> Void
  ) {
    self.tools = tools
    self.server = server
    self.language = language
    self.hasSpaces = hasSpaces
    self.hasBarChoice = hasBarChoice
    self.done = done
    _path = State(initialValue: path)
  }

  public var body: some View {
    NavigationStack(path: $path) {
      List {
        row("paintbrush", S.preferences_settings_title, S.preferences_settings_subtitle, .preferenceSettings, "preferences")
        row("square.grid.3x3", S.asset_list_settings_title, S.asset_list_settings_subtitle, .gridSettings, "grid")
        row("globe", S.language, S.setting_languages_subtitle, .languageSettings, "language")
        row("wrench.and.screwdriver", S.advanced, nil, .advancedSettings, "advanced")
        row("doc.text", S.logs, nil, .logs, "logs")
      }
      .formWidth()
      .pageColor()
      .navigationTitle(tr(S.settings))
      .inlineTitle()
      .toolbar { ToolbarItem(placement: .confirmationAction) { Button(tr(S.done), action: done) } }
      .navigationDestination(for: Route.self) { route in
        switch route {
        case .preferenceSettings: PreferencesScreen(tools.app, hasBarChoice: hasBarChoice)
        case .gridSettings: GridScreen(tools.app, hasSpaces: hasSpaces)
        case .languageSettings: LanguageScreen(language: language)
        case .advancedSettings: AdvancedScreen(tools: tools, server: server)
        case .pictureCacheSettings: if let pictures = tools.pictures { PictureCacheScreen(tools.app, caches: pictures) }
        case let .headerSettings(origin): HeadersScreen(connection: tools.connection, origin: origin)
        case .logs: LogsScreen(log: tools.log)
        default: EmptyView()
        }
      }
    }
  }
}

extension SettingsScreen {
  private func row(_ symbol: String, _ title: StringKey, _ text: StringKey?, _ route: Route, _ id: String) -> some View {
    NavigationLink(value: route) {
      Label {
        VStack(alignment: .leading) {
          Text(tr(title))
          if let text { Text(tr(text)).font(.footnote).foregroundStyle(.secondary) }
        }
      } icon: {
        Image(systemName: symbol)
      }
    }
    .accessibilityIdentifier(id)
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
  @Environment(\.strings) private var tr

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
        }
      }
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
    Section(tr(S.client_cert_title)) {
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
    // The values are secrets, and the system keeps a picture of what is on the screen when the app leaves it.
    .opacity(phase == .active ? 1 : 0)
    .navigationTitle(tr(S.headers_settings_tile_title))
    .inlineTitle()
    .toolbar {
      ToolbarItem(placement: .confirmationAction) {
        Button(tr(S.save), action: save)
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
