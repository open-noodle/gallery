import CoreAPI
import CoreLocation
import FeatureSettings
import Foundation
import NetworkExtension
import UIKit

// What automatic URL switching reads of the system: the name of the Wi-Fi, which iOS tells an app only with the Access Wi-Fi
// Information entitlement and the precise location, while in use or always.

/// The name of the Wi-Fi this device is on. Nil without one, without the precise location, or where iOS does not say.
final class SystemWifi: WifiName {
  func read() async -> String? {
    guard await WifiAccess.permission() == .allowed else { return nil }
    #if targetEnvironment(simulator)
    // The simulator has no Wi-Fi: `xcrun simctl spawn booted defaults write <bundle id> GalleryFakeWifi "Home"` stands in
    // for one while testing by hand, and an empty value for none. The permission is the real one. No device build has it.
    if let fake = UserDefaults.standard.string(forKey: "GalleryFakeWifi") { return fake.isEmpty ? nil : fake }
    #endif
    return await NEHotspotNetwork.fetchCurrent()?.ssid
  }
}

extension WifiAccess {
  @MainActor static let system = WifiAccess(
    status: { await permission() },
    request: { await LocationAsker.shared.ask() },
    openSettings: {
      if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
    }
  )

  /// Asked off the main thread, as CoreLocation wants for whether its services are on.
  static func permission() async -> WifiPermission {
    let servicesOn = await Task.detached { CLLocationManager.locationServicesEnabled() }.value
    guard servicesOn else { return .servicesOff }
    return await MainActor.run { LocationAsker.shared.permission }
  }
}

/// CoreLocation's question, while in use: the name of the Wi-Fi needs no more. Nothing of the location is ever asked for.
@MainActor final class LocationAsker: NSObject, @preconcurrency CLLocationManagerDelegate {
  static let shared = LocationAsker()
  private let manager = CLLocationManager()
  private var asking: [CheckedContinuation<WifiPermission, Never>] = []

  override private init() {
    super.init()
    manager.delegate = self
  }

  var permission: WifiPermission {
    switch manager.authorizationStatus {
    case .notDetermined: .notAsked
    case .authorizedWhenInUse, .authorizedAlways: manager.accuracyAuthorization == .fullAccuracy ? .allowed : .approximate
    default: .denied
    }
  }

  /// Answers at once where iOS would not ask.
  func ask() async -> WifiPermission {
    let servicesOn = await Task.detached { CLLocationManager.locationServicesEnabled() }.value
    guard servicesOn else { return .servicesOff }
    guard permission == .notAsked else { return permission }
    return await withCheckedContinuation { waiting in
      asking.append(waiting)
      if asking.count == 1 { manager.requestWhenInUseAuthorization() }
    }
  }

  func locationManagerDidChangeAuthorization(_: CLLocationManager) {
    guard permission != .notAsked else { return }
    let waiting = asking
    asking = []
    for one in waiting { one.resume(returning: permission) }
  }
}
