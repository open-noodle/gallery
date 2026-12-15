import CoreAPI
import CoreLocation
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign

/// What iOS lets the app know of the Wi-Fi. It tells an app the network's name only while it may use the precise location.
public enum WifiPermission: Sendable { case notAsked, allowed, approximate, denied, servicesOff }

extension WifiPermission {
  /// iOS tells the name of the Wi-Fi only with the precise location, while in use or always. Location Services are asked
  /// apart, off the main thread.
  public init(_ status: CLAuthorizationStatus, precise: Bool) {
    switch status {
    case .notDetermined: self = .notAsked
    // Restricted by parental controls or a profile: the user cannot say yes either.
    case .denied, .restricted: self = .denied
    // While in use or always.
    default: self = precise ? .allowed : .approximate
    }
  }
}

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

  /// Turned on where the name of the Wi-Fi is not to be had yet: what is read and why comes before it is.
  static func disclosesFirst(turningOn on: Bool, _ help: SwitchingHelp?) -> Bool { on && help == .ask }

  /// After the disclosure, the system's question: consent is both.
  static func agree(_ wifi: WifiAccess, _ addresses: any ServerAddresses) async -> WifiPermission {
    let now = await wifi.request()
    if agrees(now) { await addresses.disclose() }
    return now
  }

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
  /// Nil until the system said: no notice, and no disclosure, from a guess.
  @State private var permission: WifiPermission?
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
  private var help: SwitchingHelp? {
    guard wifi != nil, let permission else { return nil }
    return SwitchingHelp(disclosed: settings.disclosed, permission: permission)
  }

  private var canReorder: Bool { isOn && settings.external.count > 1 }

  /// A form greys out a disabled row's text, not that of a button with an icon.
  private var actionStyle: AnyShapeStyle { isOn ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary) }

  var body: some View {
    Form {
      Section(tr(S.current_server_address)) { CurrentAddress(link: current) }
      switching
      localSection
      externalSection
    }
    #if os(iOS)
    .environment(\.editMode, $editMode)
    .onChange(of: canReorder) { if !canReorder { editMode = .inactive } }
    #endif
    .formWidth()
    .pageColor()
    .navigationTitle(tr(S.networking_settings))
    .inlineTitle()
    #if os(iOS)
    .toolbar {
      if canReorder {
        // EditButton would set the mode of the navigation, not of this form.
        ToolbarItem(placement: .primaryAction) {
          Button(tr(editMode.isEditing ? S.done : S.edit)) {
            withAnimation { editMode = editMode.isEditing ? .inactive : .active }
          }
          .accessibilityIdentifier("reorder")
        }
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
      Button { editing = .wifi } label: { ValueRow(title: tr(S.wifi_name), value: settings.wifi, hint: tr(S.enter_wifi_name)) }
        .accessibilityIdentifier("wifi-name")
      if let local = settings.local {
        AddressRow(one: local, check: checks[local.id], onCheck: { check(local.id) }) { editing = .local }
          .accessibilityIdentifier("local-address")
      } else {
        Button { editing = .local } label: {
          ValueRow(title: tr(S.server_endpoint), value: nil, hint: tr(S.login_form_endpoint_hint))
        }
        .accessibilityIdentifier("local-address")
      }
      Button(tr(S.use_current_connection), systemImage: "wifi") { Task { await useCurrent() } }
        .foregroundStyle(actionStyle)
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
          .accessibilityActions {
            if isOn, at > 0 { Button(tr(S.settings_address_up)) { move(one.id, to: at - 1) } }
            if isOn, at < settings.external.count - 1 { Button(tr(S.settings_address_down)) { move(one.id, to: at + 1) } }
          }
      }
      .onMove { from, to in
        guard let at = from.first else { return }
        move(settings.external[at].id, to: Self.place(from: at, to: to))
      }
      .onDelete { offsets in
        let ids = offsets.map { settings.external[$0].id }
        Task { for id in ids { await addresses.removeExternal(id) } }
      }
      Button(tr(S.add_endpoint), systemImage: "plus") { editing = .new }
        .foregroundStyle(actionStyle)
        .accessibilityIdentifier("add-address")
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
        return true
      }
    case .local:
      TextSheet(
        title: S.server_endpoint, value: settings.local?.address ?? "", prompt: S.login_form_endpoint_hint, isAddress: true,
        isValid: { addresses.addressOf($0) != nil }, headers: settings.local.flatMap { addresses.originOf($0.id) }, connection: connection,
        onRemove: settings.local == nil ? nil : { await addresses.setLocal(nil) }
      ) {
        asking = nil
        guard let id = await addresses.setLocal($0) else { return false }
        check(id)
        return true
      }
    case .new:
      TextSheet(title: S.add_endpoint, value: "", prompt: S.login_form_endpoint_hint, isAddress: true, isValid: { addresses.addressOf($0) != nil }) {
        asking = nil
        guard let id = await addresses.addExternal($0) else { return false }
        check(id)
        return true
      }
    case let .external(id):
      if let one = settings.external.first(where: { $0.id == id }) {
        TextSheet(
          title: S.server_endpoint, value: one.address, prompt: S.login_form_endpoint_hint, isAddress: true,
          isValid: { addresses.addressOf($0) != nil }, headers: addresses.originOf(id), connection: connection,
          onRemove: { await addresses.removeExternal(id) }
        ) {
          asking = nil
          guard await addresses.changeExternal(id, $0) else { return false }
          check(id)
          return true
        }
      } else {
        // Removed meanwhile, here or elsewhere.
        Color.clear.onAppear { self.editing = nil }
      }
    }
  }

  // MARK: The user's

  private var question: Question? {
    guard let asking, let check = checks[asking], check.isQuestion else { return nil }
    return Question(id: asking, check: check)
  }

  /// A redirect that was followed may lead to plain http, which is asked about in turn.
  private func answer(_ question: Question) {
    asking = question.id
    Task { await addresses.check(question.id, yes: question.check) }
  }

  private func check(_ id: Int) {
    asking = id
    Task { await addresses.check(id, yes: nil) }
  }

  /// Where a dragged row ends up: the list counts its target before the row left its place.
  static func place(from: Int, to: Int) -> Int { to > from ? to - 1 : to }

  private func move(_ id: Int, to: Int) {
    guard to >= 0, to < settings.external.count else { return }
    Task { await addresses.moveExternal(id, to: to) }
  }

  private func setEnabled(_ on: Bool) {
    Task { await addresses.setEnabled(on) }
    if SwitchingHelp.disclosesFirst(turningOn: on, help) { isDisclosing = true }
  }

  private func refreshPermission() async {
    if let wifi { permission = await wifi.status() }
  }

  /// What the app reads and why, then the system's question: consent is both.
  private func agree() async {
    guard let wifi else { return }
    permission = await SwitchingHelp.agree(wifi, addresses)
  }

  private func useCurrent() async {
    switch help?.action {
    case .ask:
      isDisclosing = true
    case .openSettings:
      wifi?.openSettings()
    case nil:
      // Location Services off: the notice above says so.
      if help == nil { nameFailed = await !addresses.useCurrent() }
    }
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
  #if os(iOS)
  @Environment(\.editMode) private var editMode
  /// Reordering, where the row has room for its address alone.
  private var isEditing: Bool { editMode?.wrappedValue.isEditing == true }
  #else
  private let isEditing = false
  #endif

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
      if check != .checking, !isEditing {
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
  /// False where it could not be saved.
  let onSave: (String) async -> Bool
  @State private var text: String
  @State private var isAskingToRemove = false
  @State private var isSaving = false
  @State private var failed = false
  @Environment(\.strings) private var tr
  @Environment(\.dismiss) private var dismiss
  @Environment(\.scenePhase) private var phase

  init(
    title: StringKey, value: String, prompt: StringKey, isAddress: Bool, isValid: @escaping (String) -> Bool, headers: String? = nil,
    connection: (any ConnectionSettings)? = nil, onRemove: (() async -> Void)? = nil, onSave: @escaping (String) async -> Bool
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
          if failed { Notice(tr(S.connect_sign_in_not_saved), .problem) }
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
        ConfirmButton(tr(S.save), isEnabled: !isSaving && (isAddress ? valid : true)) {
          let typed = text
          isSaving = true
          Task {
            let saved = await onSave(typed)
            isSaving = false
            failed = !saved
            if saved { dismiss() }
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
    // A typed proxy password is not in the app switcher's picture.
    .opacity(phase == .active ? 1 : 0)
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

/// A row that opens an editor: its title as text, the value in the secondary colour, and a hint fainter still while there is none.
private struct ValueRow: View {
  let title: String
  let value: String?
  let hint: String

  var body: some View {
    LabeledContent {
      Text(value ?? hint).foregroundStyle(value == nil ? AnyShapeStyle(.tertiary) : AnyShapeStyle(.secondary))
    } label: {
      // Inside a button `.primary` is the tint.
      Text(title).foregroundStyle(isEnabled ? Color.primary : Color.secondary)
    }
  }

  @Environment(\.isEnabled) private var isEnabled
}
