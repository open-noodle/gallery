#if canImport(UIKit)
import CoreMotion
import UIKit

/// The one reader of the device's motion (38.1): gravity, for the scene on screen, read only while a scene shows. Its readings
/// go to that scene's pose and nowhere else; LintTests holds Core Motion to this file, and this module sees no network.
@MainActor final class TiltSensor {
  static let shared = TiltSensor()
  /// Apple asks for one manager in an app.
  private let manager = CMMotionManager()
  private var reader: (owner: ObjectIdentifier, take: (Double, Double, Double) -> Void)?

  /// The last one to start is the one that reads; starting again leaves the rest position to the scene.
  func start(_ owner: AnyObject, _ take: @escaping (_ x: Double, _ y: Double, _ z: Double) -> Void) {
    reader = (ObjectIdentifier(owner), take)
    guard manager.isDeviceMotionAvailable, !manager.isDeviceMotionActive else { return }
    manager.deviceMotionUpdateInterval = 1 / Double(60)
    manager.startDeviceMotionUpdates(to: .main) { [weak self] motion, _ in
      guard let g = motion?.gravity else { return }
      MainActor.assumeIsolated { self?.reader?.take(g.x, g.y, g.z) }
    }
  }

  func stop(_ owner: AnyObject) {
    guard reader?.owner == ObjectIdentifier(owner) else { return }
    reader = nil
    manager.stopDeviceMotionUpdates()
  }
}
#endif
