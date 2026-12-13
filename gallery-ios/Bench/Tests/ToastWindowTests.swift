import GalleryStrings
@testable import UIDesign
import UIKit
import XCTest

/// The toast window lies over the whole screen above the app's, so while it is up UIKit asks it about the status bar, and
/// does not ask again when the app's window changes its mind. It is up only while something is said, and then answers
/// what the app's window answers: an open memory or a viewer without its controls hides the status bar.
@MainActor final class ToastWindowTests: XCTestCase {
  private final class Owner: UIViewController {
    var hidden = false
    var light = false
    override var prefersStatusBarHidden: Bool { hidden }
    override var preferredStatusBarStyle: UIStatusBarStyle { light ? .lightContent : .darkContent }
  }

  private var main: UIWindow!
  private var toasts: ToastWindow!
  private let said = Toasts()
  /// The bench app's own window, out of the way while a test runs.
  private var others: [UIWindow] = []

  override func setUp() async throws {
    let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
    main = UIWindow(windowScene: scene)
    main.makeKeyAndVisible()
    toasts = ToastWindow(said, strings: StringCatalog.shared.strings(.english))
    toasts.attach(to: scene)
  }

  override func tearDown() async throws {
    main.rootViewController?.presentedViewController?.dismiss(animated: false)
    try? await Task.sleep(for: .seconds(0.1))
    main.isHidden = true
    for w in others { w.isHidden = false }
    others = []
    main = nil
    toasts = nil
  }

  private var window: UIWindow? { toasts.window }

  private var host: UIViewController? { window?.rootViewController }

  private func until(_ what: String, line: UInt = #line, _ so: () -> Bool) async {
    for _ in 0..<300 where !so() { try? await Task.sleep(for: .seconds(0.01)) }
    XCTAssertTrue(so(), what, line: line)
  }

  /// Nothing said, nothing over the app: the status bar is the app's.
  func testItIsUpOnlyWhileSomethingIsSaid() async throws {
    show(UIViewController())
    let window = try XCTUnwrap(window)
    XCTAssertTrue(window.isHidden)
    said.say("Added")
    await until("up") { !window.isHidden }
    said.dismiss(try XCTUnwrap(said.current))
    await until("gone") { window.isHidden }
  }

  private func show(_ c: UIViewController) {
    main.rootViewController = c
    main.isHidden = false
    for w in main.windowScene?.windows ?? [] where w.windowLevel == .normal && w !== main && !w.isHidden {
      w.isHidden = true
      others.append(w)
    }
  }

  func testWhileUpItSaysWhatTheAppsWindowSays() throws {
    let owner = Owner()
    show(owner)
    said.say("Added")
    let host = try XCTUnwrap(host)
    XCTAssertFalse(host.prefersStatusBarHidden)
    owner.hidden = true
    owner.light = true
    XCTAssertTrue(host.prefersStatusBarHidden)
    XCTAssertEqual(host.preferredStatusBarStyle, .lightContent)
  }

  /// What is presented over the full screen and takes the status bar decides it, as the viewer does.
  func testWhatIsPresentedOverTheFullScreenDecides() async throws {
    show(UIViewController())
    let over = Owner()
    over.modalPresentationStyle = .overFullScreen
    over.modalPresentationCapturesStatusBarAppearance = true
    over.hidden = true
    said.say("Added")
    main.rootViewController?.present(over, animated: false)
    for _ in 0..<100 where main.rootViewController?.presentedViewController !== over { try await Task.sleep(for: .seconds(0.01)) }
    XCTAssertTrue(try XCTUnwrap(host).prefersStatusBarHidden)
  }
}
