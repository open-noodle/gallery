#if canImport(UIKit)
import UIKit

/// Covers the whole app while it is not active and the locked folder, its question or a locked photo is on screen (30.4, spec
/// 4.6), so that the app switcher's picture and whoever looks during a system question see none of it. A window above the app's,
/// because the viewer is presented over the page. iOS cannot prevent screenshots, and nothing here tries.
@MainActor public final class LockedCover {
  private var window: UIWindow?
  private weak var scene: UIWindowScene?
  private var isActive = true
  /// What the app says is on screen.
  public var isWanted = false {
    didSet { update() }
  }

  public init() {
    let center = NotificationCenter.default
    center.addObserver(forName: UIScene.willDeactivateNotification, object: nil, queue: .main) { [weak self] _ in
      MainActor.assumeIsolated { self?.active(false) }
    }
    center.addObserver(forName: UIScene.didActivateNotification, object: nil, queue: .main) { [weak self] _ in
      MainActor.assumeIsolated { self?.active(true) }
    }
  }

  public func attach(to scene: UIWindowScene?) { self.scene = scene }

  /// Whether it covers now. For tests and the bench.
  public var isCovering: Bool { window?.isHidden == false }

  private func active(_ on: Bool) {
    isActive = on
    update()
  }

  private func update() {
    guard !isActive, isWanted, let scene else {
      window?.isHidden = true
      return
    }
    let window = self.window ?? UIWindow(windowScene: scene)
    if self.window == nil {
      window.windowLevel = .alert + 1
      let host = UIViewController()
      host.view.backgroundColor = .systemBackground
      let lock = UIImageView(image: UIImage(systemName: "lock.fill"))
      lock.tintColor = .secondaryLabel
      lock.translatesAutoresizingMaskIntoConstraints = false
      host.view.addSubview(lock)
      NSLayoutConstraint.activate([
        lock.centerXAnchor.constraint(equalTo: host.view.centerXAnchor), lock.centerYAnchor.constraint(equalTo: host.view.centerYAnchor),
      ])
      host.view.accessibilityElementsHidden = true
      window.rootViewController = host
      self.window = window
    }
    // Never the key window: the keyboard and the focus stay the app's.
    window.isHidden = false
  }
}
#endif
