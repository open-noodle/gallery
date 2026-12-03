#if canImport(UIKit)
@preconcurrency import AVFoundation
import CoreAPI
import UIKit

/// A television or a display on a cable, when the system gives the app a screen of its own (AirPlay with mirroring off, or
/// an adapter): the slide fills it while the phone keeps the controls (37.1). Nothing but a running slideshow is shown
/// there; otherwise the window is hidden and the system mirrors as it would without the app.
@MainActor public final class ExternalScreen {
  /// One for the app: there is one screen, whoever is signed in. It never holds a photo past the slideshow that showed it.
  public static let shared = ExternalScreen()

  private var window: UIWindow?
  private var slide = SlideView()
  private var isShowing = false

  init() {}

  /// The system connected a screen (`UIWindowSceneSessionRoleExternalDisplayNonInteractive`).
  public func attach(_ scene: UIWindowScene) {
    let window = UIWindow(windowScene: scene)
    let root = UIViewController()
    root.view.backgroundColor = .black
    window.rootViewController = root
    self.window = window
    place()
    window.isHidden = !isShowing
  }

  /// The screen is gone: the slideshow goes on on the phone.
  public func detach() {
    window?.isHidden = true
    window = nil
  }

  public var isConnected: Bool { window != nil }

  func show(_ image: CGImage?, look: SlideshowLook, player: AVPlayer?, label: String) {
    isShowing = true
    slide.set(look)
    if let image, image !== slide.image { slide.show(image) }
    if slide.player !== player { slide.attach(player) }
    slide.accessibilityLabel = label
    window?.isHidden = false
  }

  func zoom(_ scale: Double) { slide.zoom(scale) }

  /// The slideshow ended: nothing of it stays on the television.
  func clear() {
    isShowing = false
    slide.attach(nil)
    slide.removeFromSuperview()
    slide = SlideView()
    place()
    window?.isHidden = true
  }

  private func place() {
    guard let root = window?.rootViewController?.view else { return }
    slide.frame = root.bounds
    slide.autoresizingMask = [.flexibleWidth, .flexibleHeight]
    root.addSubview(slide)
  }
}
#endif
