import CoreTransferable
import GalleryStrings
import SwiftUI
import UniformTypeIdentifiers

extension EnvironmentValues {
  /// Translations of the locale in use: `@Environment(\.strings) private var tr`, then `tr(S.next)`.
  @Entry public var strings: Strings = deviceStrings
}

private let deviceStrings = StringCatalog.shared.strings(AppLocale.choose(Locale.preferredLanguages, from: StringCatalog.shared.locales))

/// Something to read before going on. Said aloud when it appears.
public struct Notice: View {
  public enum Kind: Sendable { case note, warning, problem }
  private let text: String
  private let kind: Kind
  private let aloud: String

  public init(_ text: String, _ kind: Kind = .warning, aloud: String? = nil) {
    self.text = text
    self.kind = kind
    self.aloud = aloud ?? text
  }

  public var body: some View {
    Label {
      Text(text).fixedSize(horizontal: false, vertical: true)
    } icon: {
      Image(systemName: kind == .note ? "checkmark.circle" : kind == .warning ? "exclamationmark.triangle" : "exclamationmark.circle")
        .foregroundStyle(kind == .note ? Color.green : kind == .warning ? .orange : .red)
        .accessibilityHidden(true)
    }
    .accessibilityElement(children: .combine)
    .accessibilityLabel(aloud)
    .onAppear { AccessibilityNotification.Announcement(aloud).post() }
    .onChange(of: aloud) { AccessibilityNotification.Announcement(aloud).post() }
  }
}

/// Addresses, names and passwords, which are left to right in every language and nobody's to correct.
public struct PlainField: View {
  public enum Content: Sendable { case address, email, password, newPassword, text }
  private let title: String
  @Binding private var text: String
  private let content: Content
  private let prompt: String?
  /// The field's, and "-show" after it the Show password button's: one set on the whole would name both the same.
  private let identifier: String?
  /// Set on the field itself, whichever of the two it is: on the whole the focus would have nowhere to go.
  private let focus: FocusState<Bool>.Binding?
  @State private var isShown = false
  @Environment(\.strings) private var tr
  @Environment(\.scenePhase) private var phase

  public init(
    _ title: String, text: Binding<String>, content: Content, prompt: String? = nil, identifier: String? = nil,
    focus: FocusState<Bool>.Binding? = nil
  ) {
    self.title = title
    _text = text
    self.content = content
    self.prompt = prompt
    self.identifier = identifier
    self.focus = focus
  }

  private var isSecret: Bool { content == .password || content == .newPassword }

  /// The system keeps a picture of what is on the screen when the app leaves it. An address may hold a proxy's password.
  static func hides(_ content: Content, _ text: String, in phase: ScenePhase) -> Bool {
    guard phase != .active else { return false }
    return switch content {
    case .password, .newPassword: true
    case .address: text.contains("@")
    case .email, .text: false
    }
  }

  public var body: some View {
    HStack {
      Group {
        if isSecret, !isShown {
          SecureField(title, text: $text, prompt: prompt.map { Text($0) })
        } else {
          TextField(title, text: $text, prompt: prompt.map { Text($0) })
        }
      }
      .environment(\.layoutDirection, .leftToRight)
      .autocorrectionDisabled()
      .modifier(Focused(focus: focus))
      .modifier(Keyboard(content: content))
      .opacity(Self.hides(content, text, in: phase) ? 0 : 1)
      // A field with a prompt is read by its prompt alone, which is an example, not its name.
      .accessibilityLabel(title)
      .modifier(Identified(identifier))
      if isSecret {
        Button(isShown ? tr(S.hide_password) : tr(S.show_password), systemImage: isShown ? "eye.slash" : "eye") { isShown.toggle() }
          .labelStyle(.iconOnly)
          .buttonStyle(.borderless)
          .frame(minWidth: 44, minHeight: 44)
          .modifier(Identified(identifier.map { "\($0)-show" }))
      }
    }
  }

  private struct Focused: ViewModifier {
    let focus: FocusState<Bool>.Binding?

    func body(content view: PlainField.Focused.Content) -> some View {
      if let focus { view.focused(focus) } else { view }
    }
  }

  private struct Keyboard: ViewModifier {
    let content: Content

    func body(content view: PlainField.Keyboard.Content) -> some View {
      #if os(iOS)
        switch content {
        case .address: view.textInputAutocapitalization(.never).keyboardType(.URL).textContentType(.URL)
        case .email: view.textInputAutocapitalization(.never).keyboardType(.emailAddress).textContentType(.username)
        case .password: view.textInputAutocapitalization(.never).textContentType(.password)
        case .newPassword: view.textInputAutocapitalization(.never).textContentType(.newPassword)
        case .text: view.textInputAutocapitalization(.never).keyboardType(.asciiCapable)
        }
      #else
        view
      #endif
    }
  }

  /// An identifier where one is given; none set otherwise, so that one set on the whole still reaches the field.
  private struct Identified: ViewModifier {
    let identifier: String?
    init(_ identifier: String?) { self.identifier = identifier }

    @ViewBuilder func body(content: PlainField.Identified.Content) -> some View {
      if let identifier { content.accessibilityIdentifier(identifier) } else { content }
    }
  }
}

/// The one thing a form is for. Shows that it is under way.
public struct MainButton: View {
  private let title: String
  private let isBusy: Bool
  private let action: () -> Void
  @Environment(\.accent) private var accent

  public init(_ title: String, isBusy: Bool = false, action: @escaping () -> Void) {
    self.title = title
    self.isBusy = isBusy
    self.action = action
  }

  public var body: some View {
    Button(action: action) {
      ZStack {
        Text(title).opacity(isBusy ? 0 : 1)
        if isBusy { ProgressView() }
      }
    }
    .button(.main, wide: true)
    // The accent, whatever tint the list around it has: under the account sheet's `.primary` it was white on white.
    .tint(accent.color)
    .listRowInsets(EdgeInsets())
    .listRowBackground(Color.clear)
    .accessibilityLabel(title)
  }
}

/// A text file that is made when it is shared.
public struct SharedText: Transferable {
  private let name: String
  private let make: @Sendable () async -> Data

  public init(name: String, make: @escaping @Sendable () async -> Data) {
    self.name = name
    self.make = make
  }

  public static var transferRepresentation: some TransferRepresentation {
    DataRepresentation(exportedContentType: .plainText) { await $0.make() }.suggestedFileName { $0.name }
  }
}

private struct FormWidth: ViewModifier {
  @State private var margin: CGFloat?

  func body(content: Content) -> some View {
    content
      .contentMargins(.horizontal, margin, for: .scrollContent)
      .onGeometryChange(for: CGFloat?.self) { $0.size.width > 660 ? ($0.size.width - 620) / 2 : nil } action: { margin = $0 }
  }
}

extension View {
  /// A form in the middle of a wide window, its background over all of it.
  public func formWidth() -> some View { modifier(FormWidth()) }

  public func inlineTitle() -> some View {
    #if os(iOS)
      navigationBarTitleDisplayMode(.inline)
    #else
      self
    #endif
  }
}
