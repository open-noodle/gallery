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

  public init(_ text: String, _ kind: Kind = .warning) {
    self.text = text
    self.kind = kind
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
    .onAppear { AccessibilityNotification.Announcement(text).post() }
    .onChange(of: text) { AccessibilityNotification.Announcement(text).post() }
  }
}

/// Addresses, names and passwords, which are left to right in every language and nobody's to correct.
public struct PlainField: View {
  public enum Content: Sendable { case address, email, password, newPassword, text }
  private let title: String
  @Binding private var text: String
  private let content: Content
  private let prompt: String?
  @State private var isShown = false
  @Environment(\.strings) private var tr

  public init(_ title: String, text: Binding<String>, content: Content, prompt: String? = nil) {
    self.title = title
    _text = text
    self.content = content
    self.prompt = prompt
  }

  private var isSecret: Bool { content == .password || content == .newPassword }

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
      .modifier(Keyboard(content: content))
      if isSecret {
        Button(isShown ? tr(S.hide_password) : tr(S.show_password), systemImage: isShown ? "eye.slash" : "eye") { isShown.toggle() }
          .labelStyle(.iconOnly)
          .buttonStyle(.borderless)
          .frame(minWidth: 44, minHeight: 44)
      }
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
}

/// The one thing a form is for. Shows that it is under way.
public struct MainButton: View {
  private let title: String
  private let isBusy: Bool
  private let action: () -> Void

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
      .frame(maxWidth: .infinity, minHeight: 32)
    }
    .buttonStyle(.borderedProminent)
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
