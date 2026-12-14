import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign

/// What iOS lets the app know of the Wi-Fi. It tells an app the network's name only while it may use the precise location.
public enum WifiPermission: Sendable { case notAsked, allowed, approximate, denied, servicesOff }

/// The system's side of the name of the Wi-Fi.
public struct WifiAccess: Sendable {
  public var status: @Sendable () async -> WifiPermission
  /// Shows the system's question where it still may; answers at once otherwise.
  public var request: @Sendable () async -> WifiPermission
  public var openSettings: @MainActor @Sendable () -> Void

  public init(
    status: @escaping @Sendable () async -> WifiPermission, request: @escaping @Sendable () async -> WifiPermission,
    openSettings: @escaping @MainActor @Sendable () -> Void
  ) {
    self.status = status
    self.request = request
    self.openSettings = openSettings
  }
}

/// Why it does not switch, and what helps. Nil where nothing keeps it from it.
enum SwitchingHelp: Equatable {
  case ask, denied, approximate, servicesOff

  enum Action { case ask, openSettings }

  init?(disclosed: Bool, permission: WifiPermission) {
    switch permission {
    case .servicesOff: self = .servicesOff
    case .denied: self = .denied
    case .approximate: self = .approximate
    case .notAsked: self = .ask
    case .allowed:
      if disclosed { return nil }
      self = .ask
    }
  }

  /// The user agreed here; it counts once the system tells the name too.
  static func agrees(_ permission: WifiPermission) -> Bool { permission == .allowed }

  var text: StringKey {
    switch self {
    case .ask: S.settings_switching_inactive
    case .denied: S.settings_switching_denied_ios
    case .approximate: S.settings_switching_precise_ios
    case .servicesOff: S.settings_switching_location_off_ios
    }
  }

  /// Location Services are a switch of the whole device, which no app may lead to.
  var action: Action? {
    switch self {
    case .ask: .ask
    case .denied, .approximate: .openSettings
    case .servicesOff: nil
    }
  }
}

enum AddressLook { case works, problem, unknown, checking }

extension AddressCheck {
  var text: StringKey {
    switch self {
    case .unchecked, .plainHTTP, .redirect: S.settings_address_unchecked
    case .checking: S.settings_address_checking
    case .works: S.settings_address_works
    case .unreachable: S.settings_address_unreachable
    case .handshake: S.connect_handshake_ios
    case .notAServer: S.connect_not_a_server
    case .localNetworkDenied: S.connect_local_network
    case .anotherServer: S.connect_other_server
    case .newNetwork: S.settings_address_new_network
    }
  }

  var look: AddressLook {
    switch self {
    case .works: .works
    case .checking: .checking
    case .unchecked, .newNetwork, .plainHTTP, .redirect: .unknown
    case .unreachable, .handshake, .notAServer, .localNetworkDenied, .anotherServer: .problem
    }
  }

  /// As the sign-in asks it.
  var questionTitle: StringKey? {
    switch self {
    case .plainHTTP: S.connect_http_title
    case .redirect: S.warning
    default: nil
    }
  }
}

extension ServerLink {
  /// What is wrong with the address in use; nil while nothing is known to be.
  var problem: StringKey? {
    if offline { return S.offline }
    if notThisServer { return S.connect_other_server }
    if localNetworkDenied { return S.connect_local_network }
    if unverifiedNetwork != nil { return S.settings_address_new_network }
    return state == .unreachable ? S.server_offline : nil
  }
}

/// Automatic URL switching (Flutter's networking settings): the local address on the Wi-Fi of that name, the first external
/// one that answers elsewhere, the address of the sign-in when none does.
struct NetworkingScreen: View {
  private enum Editing: Identifiable, Hashable {
    case wifi, local, new, external(Int)
    var id: Self { self }
  }

  let addresses: any ServerAddresses
  let wifi: WifiAccess?
  let link: LiveValue<ServerLink?>?
  let connection: any ConnectionSettings
  @State private var settings: AddressSettings
  @State private var checks: [Int: AddressCheck] = [:]
  @State private var current: ServerLink?
  @State private var permission = WifiPermission.notAsked
  @State private var editing: Editing?
  @State private var isDisclosing = false
  /// Only what the user asked for opens a question.
  @State private var asking: Int?
  @State private var nameFailed = false
  #if os(iOS)
  @State private var editMode = EditMode.inactive
  #endif
  @Environment(\.strings) private var tr
  @Environment(\.scenePhase) private var phase

  init(addresses: any ServerAddresses, wifi: WifiAccess?, link: LiveValue<ServerLink?>?, connection: any ConnectionSettings) {
    self.addresses = addresses
    self.wifi = wifi
    self.link = link
    self.connection = connection
    _settings = State(initialValue: addresses.settings.value)
    _checks = State(initialValue: addresses.checks.value)
    _current = State(initialValue: link?.value ?? nil)
  }

  private var isOn: Bool { settings.enabled }
  private var help: SwitchingHelp? { wifi == nil ? nil : SwitchingHelp(disclosed: settings.disclosed, permission: permission) }

  var body: some View {
    Form {
      Section(tr(S.current_server_address)) { CurrentAddress(link: current) }
      switching
      localSection
      externalSection
    }
    #if os(iOS)
    .environment(\.editMode, $editMode)
    #endif
    .formWidth()
    .pageColor()
    .navigationTitle(tr(S.networking_settings))
    .inlineTitle()
    #if os(iOS)
    .toolbar {
      if isOn, settings.external.count > 1 {
        ToolbarItem(placement: .primaryAction) { EditButton().accessibilityIdentifier("reorder") }
      }
    }
    #endif
    .sheet(item: $editing) { editing in sheet(editing) }
    .alert(tr(S.location_permission), isPresented: $isDisclosing) {
      Button(tr(S.grant_permission)) { Task { await agree() } }
      Button(tr(S.cancel), role: .cancel) {}
    } message: {
      Text(tr(S.location_permission_content_ios))
    }
    .modifier(Asking(question: question, onAnswer: answer, onDismiss: { asking = nil }))
    .task { for await now in addresses.settings.values() { settings = now } }
    .task { for await now in addresses.checks.values() { checks = now } }
    .task { if let link { for await now in link.values() { current = now } } }
    .task(id: phase) { if phase == .active { await refreshPermission() } }
  }

  // MARK: Sections

  private var switching: some View {
    Section {
      Toggle(isOn: Binding(get: { isOn }, set: setEnabled)) {
        VStack(alignment: .leading) {
          Text(tr(S.automatic_endpoint_switching_title))
          Text(tr(S.automatic_endpoint_switching_subtitle)).font(.footnote).foregroundStyle(.secondary)
        }
      }
      .accessibilityIdentifier("switching")
      if isOn, let help {
        Notice(tr(help.text), help == .ask ? .warning : .problem).accessibilityIdentifier("not-switching")
        switch help.action {
        case .ask: Button(tr(S.grant_permission)) { isDisclosing = true }.accessibilityIdentifier("allow-wifi")
        case .openSettings: Button(tr(S.settings)) { wifi?.openSettings() }.accessibilityIdentifier("location-settings")
        case nil: EmptyView()
        }
      }
    }
  }

  private var localSection: some View {
    Section {
      Button { editing = .wifi } label: {
        LabeledContent(tr(S.wifi_name), value: settings.wifi ?? tr(S.enter_wifi_name))
      }
      .foregroundStyle(.primary)
      .accessibilityIdentifier("wifi-name")
      if let local = settings.local {
        AddressRow(one: local, check: checks[local.id], onCheck: { check(local.id) }) { editing = .local }
          .accessibilityIdentifier("local-address")
      } else {
        Button { editing = .local } label: {
          LabeledContent(tr(S.server_endpoint), value: tr(S.login_form_endpoint_hint))
        }
        .foregroundStyle(.primary)
        .accessibilityIdentifier("local-address")
      }
      Button(tr(S.use_current_connection), systemImage: "wifi") { Task { await useCurrent() } }
        .accessibilityIdentifier("use-current")
      if nameFailed { Notice(tr(S.get_wifiname_error), .problem) }
    } header: {
      Text(tr(S.local_network))
    } footer: {
      Text(tr(S.local_network_sheet_info))
    }
    .disabled(!isOn)
  }

  private var externalSection: some View {
    Section {
      ForEach(Array(settings.external.enumerated()), id: \.element.id) { at, one in
        AddressRow(one: one, check: checks[one.id], onCheck: { check(one.id) }) { editing = .external(one.id) }
          .accessibilityIdentifier("address-\(at)")
          .accessibilityAction(named: tr(S.settings_address_up)) { move(one.id, to: at - 1) }
          .accessibilityAction(named: tr(S.settings_address_down)) { move(one.id, to: at + 1) }
      }
      .onMove { from, to in
        guard let at = from.first else { return }
        let id = settings.external[at].id
        // As the list gives it, counted before the row left its place.
        move(id, to: to > at ? to - 1 : to)
      }
      .onDelete { offsets in
        let ids = offsets.map { settings.external[$0].id }
        Task { for id in ids { await addresses.removeExternal(id) } }
      }
      Button(tr(S.add_endpoint), systemImage: "plus") { editing = .new }.accessibilityIdentifier("add-address")
    } header: {
      Text(tr(S.external_network))
    } footer: {
      Text(tr(S.external_network_sheet_info) + "\n\n" + tr(S.settings_switching_fallback))
    }
    .disabled(!isOn)
  }

  // MARK: Sheets

  @ViewBuilder private func sheet(_ editing: Editing) -> some View {
    switch editing {
    case .wifi:
      TextSheet(title: S.wifi_name, value: settings.wifi ?? "", prompt: S.your_wifi_name, isAddress: false, isValid: { _ in true }) {
        await addresses.setWifi($0)
      }
    case .local:
      TextSheet(
        title: S.server_endpoint, value: settings.local?.address ?? "", prompt: S.login_form_endpoint_hint, isAddress: true,
        isValid: { addresses.addressOf($0) != nil }, headers: settings.local.flatMap { addresses.originOf($0.id) }, connection: connection,
        onRemove: settings.local == nil ? nil : { await addresses.setLocal(nil) }
      ) {
        asking = nil
        if let id = await addresses.setLocal($0) { check(id) }
      }
    case .new:
      TextSheet(title: S.add_endpoint, value: "", prompt: S.login_form_endpoint_hint, isAddress: true, isValid: { addresses.addressOf($0) != nil }) {
        asking = nil
        if let id = await addresses.addExternal($0) { check(id) }
      }
    case let .external(id):
      if let one = settings.external.first(where: { $0.id == id }) {
        TextSheet(
          title: S.server_endpoint, value: one.address, prompt: S.login_form_endpoint_hint, isAddress: true,
          isValid: { addresses.addressOf($0) != nil }, headers: addresses.originOf(id), connection: connection,
          onRemove: { await addresses.removeExternal(id) }
        ) {
          asking = nil
          if await addresses.changeExternal(id, $0) { check(id) }
        }
      }
    }
  }

  // MARK: The user's

  private var question: Question? {
    guard let asking, let check = checks[asking], check.isQuestion else { return nil }
    return Question(id: asking, check: check)
  }

  private func answer(_ question: Question) {
    asking = nil
    Task { await addresses.check(question.id, yes: question.check) }
  }

  private func check(_ id: Int) {
    asking = id
    Task { await addresses.check(id, yes: nil) }
  }

  private func move(_ id: Int, to: Int) {
    guard to >= 0, to < settings.external.count else { return }
    Task { await addresses.moveExternal(id, to: to) }
  }

  private func setEnabled(_ on: Bool) {
    Task { await addresses.setEnabled(on) }
    if on, help == .ask { isDisclosing = true }
  }

  private func refreshPermission() async {
    if let wifi { permission = await wifi.status() }
  }

  /// What the app reads and why, then the system's question: consent is both.
  private func agree() async {
    guard let wifi else { return }
    permission = await wifi.request()
    if SwitchingHelp.agrees(permission) { await addresses.disclose() }
  }

  private func useCurrent() async {
    guard settings.disclosed, SwitchingHelp.agrees(permission) else {
      isDisclosing = true
      return
    }
    nameFailed = await !addresses.useCurrent()
  }
}

/// The address in use, and what is wrong with it.
private struct CurrentAddress: View {
  let link: ServerLink?
  @Environment(\.strings) private var tr

  var body: some View {
    let problem = link?.problem
    HStack(spacing: 14) {
      Image(systemName: link == nil ? "questionmark.circle" : problem == nil ? "checkmark.circle.fill" : "exclamationmark.triangle.fill")
        .foregroundStyle(link == nil ? AnyShapeStyle(.secondary) : problem == nil ? AnyShapeStyle(.tint) : AnyShapeStyle(.red))
        .accessibilityHidden(true)
      VStack(alignment: .leading) {
        Text(link?.address ?? "--").environment(\.layoutDirection, .leftToRight)
        if let problem { Text(tr(problem)).font(.footnote).foregroundStyle(.secondary) }
      }
    }
    .accessibilityElement(children: .combine)
    .accessibilityIdentifier("current-address")
  }
}

/// An address, what came of its last check, and a button to check it now. Tapped, it is edited.
private struct AddressRow: View {
  let one: KnownAddress
  let check: AddressCheck?
  let onCheck: () -> Void
  let onEdit: () -> Void
  @Environment(\.strings) private var tr
  @Environment(\.isEnabled) private var isEnabled

  var body: some View {
    let check = check ?? .unchecked
    HStack(spacing: 14) {
      Group {
        switch check.look {
        case .checking: ProgressView()
        case .works: Image(systemName: "checkmark.circle.fill").foregroundStyle(.tint)
        case .problem: Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(isEnabled ? AnyShapeStyle(.red) : AnyShapeStyle(.secondary))
        case .unknown: Image(systemName: "questionmark.circle").foregroundStyle(.secondary)
        }
      }
      .frame(width: 24)
      .accessibilityHidden(true)
      Button(action: onEdit) {
        VStack(alignment: .leading, spacing: 2) {
          Text(one.address).environment(\.layoutDirection, .leftToRight).foregroundStyle(.primary)
          Text(tr(check.text)).font(.footnote).foregroundStyle(.secondary).accessibilityIdentifier("check-result-\(one.id)")
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .contentShape(.rect)
      }
      .buttonStyle(.plain)
      .accessibilityHint(tr(S.edit))
      if check != .checking {
        Button(tr(S.settings_address_check), action: onCheck)
          .buttonStyle(.borderless)
          .font(.subheadline)
          .accessibilityIdentifier("check-\(one.id)")
      }
    }
  }
}

/// One value to type, saved by ✓. An address offers its headers and removing it too.
private struct TextSheet: View {
  let title: StringKey
  let prompt: StringKey
  let isAddress: Bool
  let isValid: (String) -> Bool
  var headers: String?
  var connection: (any ConnectionSettings)?
  var onRemove: (() async -> Void)?
  let onSave: (String) async -> Void
  @State private var text: String
  @State private var isAskingToRemove = false
  @Environment(\.strings) private var tr
  @Environment(\.dismiss) private var dismiss

  init(
    title: StringKey, value: String, prompt: StringKey, isAddress: Bool, isValid: @escaping (String) -> Bool, headers: String? = nil,
    connection: (any ConnectionSettings)? = nil, onRemove: (() async -> Void)? = nil, onSave: @escaping (String) async -> Void
  ) {
    self.title = title
    self.prompt = prompt
    self.isAddress = isAddress
    self.isValid = isValid
    self.headers = headers
    self.connection = connection
    self.onRemove = onRemove
    self.onSave = onSave
    _text = State(initialValue: value)
  }

  private var isBlank: Bool { text.trimmingCharacters(in: .whitespaces).isEmpty }
  private var valid: Bool { isAddress ? isValid(text) : true }

  var body: some View {
    NavigationStack {
      Form {
        Section {
          PlainField(tr(title), text: $text, content: isAddress ? .address : .text, prompt: tr(prompt))
            .accessibilityIdentifier("dialog-text")
          if isAddress, !isBlank, !valid { Notice(tr(S.validate_endpoint_error), .problem) }
        }
        if let headers, let connection {
          Section {
            NavigationLink {
              HeadersScreen(connection: connection, origin: headers)
            } label: {
              LabeledContent(tr(S.headers_settings_tile_title), value: connection.headers.value[headers].map { "\($0.count)" } ?? "")
            }
            .accessibilityIdentifier("address-headers")
          }
        }
        if onRemove != nil {
          Section {
            Button(tr(S.remove), role: .destructive) { isAskingToRemove = true }.accessibilityIdentifier("remove-address")
          }
        }
      }
      .formWidth()
      .pageColor()
      .navigationTitle(tr(title))
      .inlineTitle()
      .toolbar {
        CancelButton { dismiss() }
        ConfirmButton(tr(S.save), isEnabled: isAddress ? valid : true) {
          let typed = text
          Task {
            await onSave(typed)
            dismiss()
          }
        }
      }
      .confirmationDialog(tr(S.remove), isPresented: $isAskingToRemove, titleVisibility: .hidden) {
        Button(tr(S.remove), role: .destructive) {
          Task {
            await onRemove?()
            dismiss()
          }
        }
        Button(tr(S.cancel), role: .cancel) {}
      }
    }
    .presentationDetents([.large])
  }
}

/// A question of an address the user checked, and of which.
private struct Question: Identifiable {
  let id: Int
  let check: AddressCheck
}

/// The same question, and the same answers, as when signing in.
private struct Asking: ViewModifier {
  let question: Question?
  let onAnswer: (Question) -> Void
  let onDismiss: () -> Void
  @Environment(\.strings) private var tr

  func body(content: Content) -> some View {
    let isAsking = Binding { question != nil } set: { if !$0 { onDismiss() } }
    content.alert(question.flatMap { $0.check.questionTitle }.map { tr($0) } ?? "", isPresented: isAsking, presenting: question) { shown in
      Button(tr(S.continue)) { onAnswer(shown) }
      Button(tr(S.cancel), role: .cancel, action: onDismiss)
    } message: { shown in
      switch shown.check {
      case let .plainHTTP(server): Text(tr(S.connect_http_warning, ["server": .text(server)]))
      case let .redirect(from, to): Text(tr(S.connect_redirect, ["from": .text(from), "to": .text(to)]))
      default: EmptyView()
      }
    }
  }
}
