import CoreModel
import Foundation

/// Where the phone is, asked once on the user's word (24.2). The place stays on the phone: it only moves the map.
@MainActor public protocol Whereabouts: AnyObject {
  var servicesOn: Bool { get async }
  var access: LocationAccess { get }
  /// Shows the system's question; true when the answer allows it.
  func ask() async -> Bool
  /// Nil when it cannot be told within a few seconds.
  func now() async -> Coordinate?
}

#if canImport(UIKit)
import CoreLocation

/// CoreLocation, while in use only.
@MainActor public final class SystemWhereabouts: NSObject, Whereabouts, @preconcurrency CLLocationManagerDelegate {
  private let manager = CLLocationManager()
  private var asking: CheckedContinuation<Bool, Never>?
  private var locating: CheckedContinuation<Coordinate?, Never>?
  static let patience: Duration = .seconds(5)

  public override init() {
    super.init()
    manager.delegate = self
    manager.desiredAccuracy = kCLLocationAccuracyHundredMeters
  }

  /// Asked off the main thread, as CoreLocation wants.
  public var servicesOn: Bool { get async { await Task.detached { CLLocationManager.locationServicesEnabled() }.value } }

  public var access: LocationAccess {
    switch manager.authorizationStatus {
    case .notDetermined: .notAsked
    case .authorizedWhenInUse, .authorizedAlways: .allowed
    case .restricted: .restricted
    default: .denied
    }
  }

  public func ask() async -> Bool {
    guard access == .notAsked, asking == nil else { return access == .allowed }
    return await withCheckedContinuation { waiting in
      asking = waiting
      manager.requestWhenInUseAuthorization()
    }
  }

  public func now() async -> Coordinate? {
    guard access == .allowed, locating == nil else { return nil }
    let late = Task { [weak self] in
      try? await Task.sleep(for: Self.patience)
      self?.found(nil)
    }
    defer { late.cancel() }
    return await withCheckedContinuation { waiting in
      locating = waiting
      manager.requestLocation()
    }
  }

  private func found(_ at: Coordinate?) {
    guard let waiting = locating else { return }
    locating = nil
    waiting.resume(returning: at)
  }

  public func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
    guard access != .notAsked, let waiting = asking else { return }
    asking = nil
    waiting.resume(returning: access == .allowed)
  }

  public func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
    found(locations.last.map { Coordinate(latitude: $0.coordinate.latitude, longitude: $0.coordinate.longitude) })
  }

  public func locationManager(_ manager: CLLocationManager, didFailWithError error: any Error) { found(nil) }
}
#endif
