import CoreAPI
import Foundation

/// The time zone the device is in, also after it landed somewhere else.
public final class DeviceZone: Sendable {
  public let zone: LiveValue<TimeZone>

  public convenience init() {
    self.init(NotificationCenter.default) {
      NSTimeZone.resetSystemTimeZone()
      return TimeZone.current
    }
  }

  init(_ center: NotificationCenter, now: @escaping @Sendable () -> TimeZone) {
    let zone = LiveValue(now())
    self.zone = zone
    _ = center.addObserver(forName: .NSSystemTimeZoneDidChange, object: nil, queue: nil) { _ in zone.set(now()) }
  }
}
