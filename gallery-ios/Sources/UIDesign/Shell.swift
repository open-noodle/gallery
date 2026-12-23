import CoreGraphics
import GalleryStrings
import Observation
import SwiftUI
import UIMotion

/// The person a header shows.
public struct ShellPerson: Equatable, @unchecked Sendable {  // CGImage never changes.
  public var name: String
  public var color: String
  public var image: CGImage?

  public init(name: String = "", color: String = "primary", image: CGImage? = nil) {
    self.name = name
    self.color = color
    self.image = image
  }
}

/// What the header says about the backup. A check only when nothing is waiting; nothing while it is not known.
public enum BackupMark: Hashable, Sendable {
  case unknown, off, waiting, working, attention, done

  public var symbol: String? {
    switch self {
    case .unknown: nil
    case .off: "icloud.slash"
    case .waiting: "clock"
    case .working: "arrow.up"
    case .attention: "exclamationmark"
    case .done: "checkmark"
    }
  }
}

/// What is wrong with the backup when the picture says so, and what to do about it: the account sheet says it first.
public struct BackupTrouble: Equatable, Sendable {
  public let text: String
  public let action: String

  public init(text: String, action: String) {
    self.text = text
    self.action = action
  }
}

/// A page's own search: the page, by its route, and what its field holds.
public struct TypedOnPage: Equatable {
  public let page: AnyHashable
  public let text: String

  public init(page: some Hashable, text: String) {
    self.page = AnyHashable(page)
    self.text = text
  }
}

public struct Toast: Identifiable {
  public let id = UUID()
  public let text: String
  public let undo: (() -> Void)?
}

/// What every page of the shell shows of the app around it, and how it speaks to it. One per window.
@MainActor @Observable
public final class ShellContext {
  public var isOffline = false
  public var isSyncing = false
  public var readOnly = false
  public var person = ShellPerson()
  public var backup = BackupMark.unknown
  /// Set while the picture has its "!": the sheet behind it says why and offers the way out.
  public var backupTrouble: BackupTrouble?
  @ObservationIgnored public var openBackup: () -> Void = {}
  public var isAccountOpen = false
  /// A receiver shows the photos: every main bar has its mark.
  public var isCasting = false
  @ObservationIgnored public var openCast: () -> Void = {}
  public private(set) var toast: Toast?
  @ObservationIgnored public var onReadOnly: (Bool) -> Void = { _ in }
  /// The actions' toasts, which stand above the viewer and keep a cover and a longer time under VoiceOver. Once they are
  /// there everything is said through them, so that two toasts never stand on each other.
  @ObservationIgnored public var toasts: Toasts? { didSet { toasts?.clearsSearch = isSearching } }
  /// A search is open: toasts stand above its field and bar.
  public var isSearching = false { didSet { toasts?.clearsSearch = isSearching } }

  /// What is typed in the search of the page searched, for a page that filters its own list. Nil while none is.
  public var typed: TypedOnPage?

  /// What is typed on `page`, a route; nothing while another page is searched, or none.
  public func typed(on page: some Hashable) -> String {
    guard let typed, typed.page == AnyHashable(page) else { return "" }
    return typed.text
  }

  public init() {}

  public func say(_ text: String, undo: (() -> Void)? = nil) {
    if let toasts {
      let then: (@MainActor () -> Void)? = if let undo { { undo() } } else { nil }
      return toasts.say(text, undo: then)
    }
    toast = Toast(text: text, undo: undo)
  }

  public func dismissToast(_ toast: Toast) { if self.toast?.id == toast.id { self.toast = nil } }
}

/// The picture or the first letter of a name.
public struct PersonCircle: View {
  private let person: ShellPerson
  private let size: CGFloat
  private let isMuted: Bool
  @Environment(\.colorScheme) private var scheme
  @Environment(\.accent) private var accent

  public init(_ person: ShellPerson, size: CGFloat, isMuted: Bool = false) {
    self.person = person
    self.size = size
    self.isMuted = isMuted
  }

  /// The Flutter app's, by the server's names (`user.model.dart`).
  private static let colors: [String: UInt32] = [
    "pink": 0xF472B6, "red": 0xEF4444, "yellow": 0xEAB308, "blue": 0x3B82F6, "green": 0x16A34A, "purple": 0x9333EA, "orange": 0xEA580C,
    "gray": 0x4B5563, "amber": 0xD97706,
  ]

  private var rgb: UInt32 { isMuted ? 0x8E8E93 : Self.colors[person.color] ?? accent.rgb(scheme) }

  public var body: some View {
    ZStack {
      Circle().fill(Color(rgb: rgb).gradient)
      if let image = person.image {
        Image(decorative: image, scale: 1).resizable().scaledToFill().saturation(isMuted ? 0 : 1)
      } else {
        Text(person.name.first.map { String($0).uppercased() } ?? "")
          .font(.system(size: size * 0.45, weight: .semibold)).foregroundStyle(Color.on(rgb: rgb))
      }
    }
    .frame(width: size, height: size)
    .clipShape(.circle)
  }
}

/// Opens the account sheet; held, it switches the view-only mode.
public struct AvatarButton: View {
  private let size: CGFloat
  @Environment(ShellContext.self) private var shell
  @Environment(\.strings) private var tr

  public init(size: CGFloat = Approved.Shell.avatar) { self.size = size }

  public var body: some View {
    PersonCircle(shell.person, size: size, isMuted: shell.readOnly)
      .overlay(alignment: .bottomTrailing) { badge }
      .padding(3)
      .contentShape(.circle)
      // No button: the end of holding it would be a tap, too.
      .onTapGesture { shell.isAccountOpen = true }
      .onLongPressGesture(perform: toggle)
      .accessibilityElement()
      .accessibilityAddTraits(.isButton)
      .accessibilityAction { shell.isAccountOpen = true }
      .accessibilityLabel(tr(S.account))
      // What the badge shows, in words.
      .accessibilityValue(state ?? "")
      .accessibilityAction(named: tr(S.advanced_settings_readonly_mode_title), toggle)
      .accessibilityIdentifier("account")
  }

  /// The badge's words: read-only mode, or the backup's state.
  private var state: String? {
    if shell.readOnly { return tr(S.advanced_settings_readonly_mode_title) }
    return switch shell.backup {
    case .unknown: nil
    case .off: tr(S.account_backup_off)
    case .waiting: tr(S.account_backup_waiting)
    case .working: tr(S.account_backup_working)
    case .attention: tr(S.account_backup_attention)
    case .done: tr(S.account_backup_done)
    }
  }

  private func toggle() {
    #if canImport(UIKit)
      Haptics.shared.play(.longPress)
    #endif
    shell.onReadOnly(!shell.readOnly)
  }

  @ViewBuilder private var badge: some View {
    let symbol = shell.readOnly ? "eye.fill" : shell.backup.symbol
    if let symbol {
      Image(systemName: symbol).font(.system(size: size * 0.23, weight: .bold)).frame(width: size * 0.44, height: size * 0.44)
        .background(.background, in: .circle)
        .offset(x: size * 0.06, y: size * 0.06)
        .symbolSays(state ?? "")
    }
  }
}

/// One quiet mark, no toast, no dialog.
public struct OfflineMark: View {
  private let isShort: Bool
  @Environment(ShellContext.self) private var shell
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  public init(isShort: Bool = false) { self.isShort = isShort }

  public var body: some View {
    ZStack {
      if shell.isOffline {
        Label(tr(S.offline), systemImage: "icloud.slash")
          .labelStyle(AnyStyle(isShort: isShort))
          .font(.footnote.weight(.medium)).foregroundStyle(.secondary)
          .accessibilityLabel(tr(S.offline))
          .accessibilityIdentifier("offline")
          .transition(.opacity)
      }
    }
    .animation(policy.fade(Motion.base), value: shell.isOffline)
  }

  private struct AnyStyle: LabelStyle {
    let isShort: Bool
    func makeBody(configuration c: Configuration) -> some View {
      HStack(spacing: 4) {
        c.icon
        if !isShort { c.title.lineLimit(1) }
      }
    }
  }
}

/// Fades in when a sync goes on for a moment, and never moves content.
public struct SyncLine: View {
  @Environment(ShellContext.self) private var shell
  @Environment(\.motionPolicy) private var policy
  @State private var isLate = false

  public init() {}

  public var body: some View {
    ZStack {
      if shell.isSyncing && isLate {
        Sweep(isStill: policy.reduced).frame(height: 2).transition(.opacity).accessibilityIdentifier("sync-line")
      }
    }
    .frame(maxWidth: .infinity)
    .accessibilityHidden(true)
    .task(id: shell.isSyncing) {
      let on = shell.isSyncing
      withAnimation(policy.fade(Motion.base)) { isLate = false }
      guard on, (try? await Task.sleep(for: .seconds(Approved.Shell.syncPatience))) != nil else { return }
      withAnimation(policy.fade(Motion.base)) { isLate = true }
    }
  }
}

/// A stretch of the accent running along a faint track, again and again, as Android's indeterminate bar: the system's
/// linear progress view stands still on iOS 26. Still under Reduce Motion.
private struct Sweep: View {
  let isStill: Bool
  @Environment(\.accent) private var accent

  var body: some View {
    GeometryReader { geo in
      let w = geo.size.width
      ZStack(alignment: .leading) {
        Capsule().fill(accent.color.opacity(0.2))
        if isStill {
          Capsule().fill(accent.color.opacity(0.6))
        } else {
          TimelineView(.animation) { time in
            let t = time.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: Motion.sweep) / Motion.sweep
            // Eased in and out, from just before the leading edge to just past the trailing one.
            let e = t * t * (3 - 2 * t), part = 0.35
            Capsule().fill(accent.color).frame(width: w * part).offset(x: w * (e * (1 + part) - part))
          }
        }
      }
      .clipShape(.capsule)
    }
  }
}

/// A tab's first page has scrolled under the header the shell draws over it (the logo, the tab's name, the account's picture):
/// the shell lays a blur behind that header, down past its words.
public struct HeaderScrolledKey: PreferenceKey {
  public static let defaultValue = false
  public static func reduce(value: inout Bool, nextValue: () -> Bool) { value = value || nextValue() }
}

private struct ScrollsUnderHeader: ViewModifier {
  @State private var isUnder = false

  func body(content: Content) -> some View {
    content
      .onScrollGeometryChange(for: Bool.self) { $0.contentOffset.y + $0.contentInsets.top > 1 } action: { _, now in isUnder = now }
      .preference(key: HeaderScrolledKey.self, value: isUnder)
  }
}

extension View {
  /// On the scroll view of a tab's first page: says when what it shows has gone under the shell's header.
  public func scrollsUnderHeader() -> some View { modifier(ScrollsUnderHeader()) }
}

/// Under the title, once photos are there: they darken and blur towards the top, and what stands on it is white, as in the
/// system's Photos app. At the very top nothing covers the first row.
public struct Scrim: View {
  private let height: CGFloat
  private let solid: CGFloat
  private let isOn: Bool
  /// Full strength for `solid` points from the top (down to just under the title), fading out over the rest of `height`.
  public init(height: CGFloat, solid: CGFloat, isOn: Bool) {
    self.height = height
    self.solid = min(solid, height)
    self.isOn = isOn
  }

  public var body: some View {
    let edge = height > 0 ? solid / height : 0
    ZStack {
      // A light blur, not a grey band: the photos show to the very top.
      Rectangle().fill(.ultraThinMaterial).opacity(0.55)
        .mask(LinearGradient(stops: Self.fade(edge) { .black.opacity($0) }, startPoint: .top, endPoint: .bottom))
      LinearGradient(
        stops: [.init(color: .black.opacity(0.36), location: 0)] + Self.fade(edge) { .black.opacity(0.22 * $0) }.dropFirst(),
        startPoint: .top, endPoint: .bottom
      )
    }
    .environment(\.colorScheme, .dark)
    .frame(height: height)
    .opacity(isOn ? 1 : 0)
    .allowsHitTesting(false)
    .accessibilityHidden(true)
  }

  /// Full until `edge`, then eased out to nothing at the bottom: no line where it stops.
  private static func fade(_ edge: CGFloat, _ color: (Double) -> Color) -> [Gradient.Stop] {
    [.init(color: color(1), location: 0)] + (0...8).map { n in
      let t = Double(n) / 8, eased = 1 - t * t * (3 - 2 * t)
      return .init(color: color(eased), location: edge + (1 - edge) * t)
    }
  }
}

/// A word about what just happened, above the bar.
public struct ToastView: View {
  @Environment(ShellContext.self) private var shell
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  public init() {}

  public var body: some View {
    VStack {
      Spacer()
      if let toast = shell.toast {
        HStack(spacing: 12) {
          Text(toast.text).font(.subheadline.weight(.medium)).accessibilityIdentifier("toast")
          if let undo = toast.undo {
            Button(tr(S.undo)) {
              undo()
              shell.dismissToast(toast)
            }
            .font(.subheadline.weight(.semibold))
          }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .frame(minHeight: 48)
        .glassEffect(.regular.interactive(), in: .capsule)
        .padding(.horizontal, 20)
        .transition(policy.reduced ? .opacity : .move(edge: .bottom).combined(with: .opacity))
        .id(toast.id)
        .task(id: toast.id) {
          AccessibilityNotification.Announcement(toast.text).post()
          try? await Task.sleep(for: .seconds(toast.undo == nil ? Approved.Toast.seconds : Approved.Toast.withUndo))
          if !Task.isCancelled { shell.dismissToast(toast) }
        }
      }
    }
    .padding(.bottom, shell.isSearching ? Approved.Shell.toastSearch : Approved.Shell.toastBottom)
    .animation(policy.reduced ? policy.fade() : Motion.snappy.animation, value: shell.toast?.id)
  }
}

/// Why a page shows nothing, and what to do about it.
public struct EmptyMessage: View {
  private let symbol: String
  private let title: String
  private let text: String
  private let action: (title: String, run: () -> Void)?
  private let others: [Other]
  @Environment(\.motionPolicy) private var policy
  @State private var isShown = false

  /// One of several ways out, each as important as the other: a secondary button.
  public struct Other {
    public let title: String
    public let identifier: String
    public let run: () -> Void

    public init(_ title: String, identifier: String, run: @escaping () -> Void) {
      self.title = title
      self.identifier = identifier
      self.run = run
    }
  }

  public init(_ symbol: String, _ title: String, _ text: String, action: (title: String, run: () -> Void)? = nil) {
    self.symbol = symbol
    self.title = title
    self.text = text
    self.action = action
    others = []
  }

  public init(_ symbol: String, _ title: String, _ text: String, actions: [Other]) {
    self.symbol = symbol
    self.title = title
    self.text = text
    action = nil
    others = actions
  }

  public var body: some View {
    ContentUnavailableView {
      Label(title, systemImage: symbol)
    } description: {
      Text(text)
    } actions: {
      if let action { Button(action.title, action: action.run).button(.main).accessibilityIdentifier("empty-action") }
      ForEach(others.indices, id: \.self) { i in
        Button(others[i].title, action: others[i].run).button(.secondary).accessibilityIdentifier(others[i].identifier)
      }
    }
    .opacity(isShown ? 1 : 0)
    .onAppear { withAnimation(policy.fade(Motion.base)) { isShown = true } }
  }
}
