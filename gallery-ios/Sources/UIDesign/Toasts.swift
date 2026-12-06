import CoreGraphics
import GalleryStrings
import Observation
import SwiftUI
import UIMotion

/// A word about what just happened.
public struct ToastMessage: Identifiable {
  public let id = UUID()
  public let text: String
  /// A photo of those it is about.
  public let cover: CGImage?
  public let undo: (@MainActor () -> Void)?

  public init(_ text: String, cover: CGImage? = nil, undo: (@MainActor () -> Void)? = nil) {
    self.text = text
    self.cover = cover
    self.undo = undo
  }
}

/// What is said, one at a time: the next takes the place of the last. One per window.
@MainActor @Observable public final class Toasts {
  public private(set) var current: ToastMessage?
  /// A search is open: toasts stand above its field and bar (search spec 6.7.1).
  public var clearsSearch = false
  /// Where it is in its window.
  @ObservationIgnored var frame = CGRect.null

  public init() {}

  public func say(_ text: String, cover: CGImage? = nil, undo: (@MainActor () -> Void)? = nil) {
    current = ToastMessage(text, cover: cover, undo: undo)
  }

  public func dismiss(_ toast: ToastMessage) { if current?.id == toast.id { current = nil } }

  /// How long one stays. With VoiceOver or Switch Control its button has to be found first.
  nonisolated public static func seconds(hasUndo: Bool, assisted: Bool) -> Double {
    let usual = hasUndo ? Approved.Toast.withUndo : Approved.Toast.seconds
    return assisted ? usual * 4 : usual
  }
}

/// Above the bar.
public struct ToastOverlay: View {
  private let toasts: Toasts
  private let policy: MotionPolicy
  @Environment(\.strings) private var tr
  @Environment(\.accessibilityVoiceOverEnabled) private var voiceOver
  @Environment(\.accessibilitySwitchControlEnabled) private var switches
  @AccessibilityFocusState private var isFocused: Bool

  public init(_ toasts: Toasts, policy: MotionPolicy) {
    self.toasts = toasts
    self.policy = policy
  }

  public var body: some View {
    VStack {
      Spacer()
      if let toast = toasts.current {
        HStack(spacing: 12) {
          if let cover = toast.cover {
            Image(decorative: cover, scale: 1).resizable().scaledToFill().frame(width: 34, height: 34).clipShape(.rect(cornerRadius: 9))
          }
          Text(toast.text).font(.subheadline.weight(.medium)).fixedSize(horizontal: false, vertical: true)
            .accessibilityIdentifier("toast")
          if let undo = toast.undo {
            Button(tr(S.undo)) {
              undo()
              toasts.dismiss(toast)
            }
            .font(.subheadline.weight(.semibold))
            .accessibilityIdentifier("toast-undo")
          }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .frame(minHeight: 48)
        .glassEffect(.regular.interactive(), in: .capsule)
        .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { toasts.frame = $0 }
        .padding(.horizontal, 20)
        .dynamicTypeSize(...DynamicTypeSize.accessibility3)
        .accessibilityElement(children: .contain)
        .accessibilityAction(.escape) { toasts.dismiss(toast) }
        .transition(policy.reduced ? .opacity : .move(edge: .bottom).combined(with: .opacity))
        .id(toast.id)
        .task(id: toast.id) {
          AccessibilityNotification.Announcement(toast.text).post()
          let seconds = Toasts.seconds(hasUndo: toast.undo != nil, assisted: voiceOver || switches)
          try? await Task.sleep(for: .seconds(seconds))
          if !Task.isCancelled { toasts.dismiss(toast) }
        }
      }
    }
    .padding(.bottom, toasts.clearsSearch ? Approved.Shell.toastSearch : Approved.Shell.toastBottom)
    .animation(policy.reduced ? policy.fade() : Motion.snappy.animation, value: toasts.current?.id)
  }
}

#if canImport(UIKit)
import UIKit

/// A window above everything the app presents, such as the viewer, for what is said. It takes no touch beside the toast's own.
@MainActor public final class ToastWindow {
  private(set) var window: UIWindow?
  private let toasts: Toasts
  private let strings: Strings

  public init(_ toasts: Toasts, strings: Strings) {
    self.toasts = toasts
    self.strings = strings
  }

  /// Again for the same scene changes nothing.
  public func attach(to scene: UIWindowScene?) {
    guard let scene, window?.windowScene !== scene else { return }
    let window = Passing(windowScene: scene)
    window.windowLevel = .normal + 1
    window.backgroundColor = .clear
    window.toasts = toasts
    let host = Host(rootView: Shown(toasts: toasts, strings: strings))
    host.home = window
    host.view.backgroundColor = .clear
    window.rootViewController = host
    // Never the key window: the keyboard is the app's.
    self.window = window
    follow()
  }

  /// There only while something is said. A window over the whole screen above the app's decides the status bar, and
  /// UIKit does not ask it again when the app's own window changes its mind: an open memory, or the viewer without its
  /// controls, could not hide the status bar while this one was up.
  private func follow() {
    guard let window else { return }
    let shown = withObservationTracking { toasts.current != nil } onChange: { [weak self] in
      DispatchQueue.main.async { MainActor.assumeIsolated { self?.follow() } }
    }
    if shown {
      hiding = nil
      if window.isHidden {
        window.isHidden = false
        window.rootViewController?.setNeedsStatusBarAppearanceUpdate()
      }
      return
    }
    guard !window.isHidden, hiding == nil else { return }
    // After its way out.
    let wait = Motion.snappy.layer("opacity", from: 0).duration
    let id = UUID()
    hiding = id
    DispatchQueue.main.asyncAfter(deadline: .now() + wait) { [weak self] in
      MainActor.assumeIsolated {
        guard let self, self.hiding == id, self.toasts.current == nil else { return }
        self.hiding = nil
        self.window?.isHidden = true
      }
    }
  }

  private var hiding: UUID?

  /// While it is up it decides the status bar: it says what the app's own window says.
  private final class Host: UIHostingController<Shown> {
    weak var home: UIWindow?
    override var prefersStatusBarHidden: Bool {
      ToastWindow.statusBarOwner(besides: home, \.childForStatusBarHidden)?.prefersStatusBarHidden ?? false
    }
    override var preferredStatusBarStyle: UIStatusBarStyle {
      ToastWindow.statusBarOwner(besides: home, \.childForStatusBarStyle)?.preferredStatusBarStyle ?? .default
    }
    override var preferredStatusBarUpdateAnimation: UIStatusBarAnimation {
      ToastWindow.statusBarOwner(besides: home, \.childForStatusBarHidden)?.preferredStatusBarUpdateAnimation ?? .fade
    }
  }

  /// What decides the status bar in the app's own window, as UIKit picks it: what is presented over the full screen or
  /// takes the status bar with it, then the children it names.
  static func statusBarOwner(
    besides mine: UIWindow?, _ child: KeyPath<UIViewController, UIViewController?>
  ) -> UIViewController? {
    let windows = mine?.windowScene?.windows.filter { $0 !== mine && !$0.isHidden && $0.windowLevel == .normal } ?? []
    var owner = windows.last?.rootViewController
    while let next = owner?.presentedViewController, !next.isBeingDismissed,
      next.modalPresentationCapturesStatusBarAppearance || [.fullScreen, .overFullScreen].contains(next.modalPresentationStyle)
    {
      owner = next
    }
    while let next = owner?[keyPath: child] { owner = next }
    return owner
  }

  private struct Shown: View {
    let toasts: Toasts
    let strings: Strings
    @Environment(\.motionPolicy) private var policy
    var body: some View { ToastOverlay(toasts, policy: policy).environment(\.strings, strings) }
  }

  private final class Passing: UIWindow {
    weak var toasts: Toasts?
    override var canBecomeKey: Bool { false }

    /// The hosting view is everywhere; only where the toast is, is it anything.
    override func hitTest(_ point: CGPoint, with event: UIEvent?) -> UIView? {
      guard let toasts, toasts.current != nil, toasts.frame.contains(point) else { return nil }
      return super.hitTest(point, with: event)
    }
  }
}
#endif
