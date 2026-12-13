import Foundation

/// What iOS says of this app and the location.
public enum LocationAccess: Sendable { case notAsked, allowed, denied, restricted }

/// What "Show my location" does (`map_utils.dart` `checkPermAndGetLocation`). Nothing is asked before the user taps, and the
/// phone's place only moves the map: it never leaves the phone.
public enum LocateStep: Equatable, Sendable {
  /// Location services are off for every app: say so, and offer the settings.
  case turnOn
  /// The system asks; its prompt says why, from the app's usage description.
  case ask
  case locate
  /// Refused before: say why it is wanted, and open the settings only if the user agrees.
  case explainAndOpenSettings
}

public func locateStep(servicesOn: Bool, access: LocationAccess) -> LocateStep {
  guard servicesOn else { return .turnOn }
  switch access {
  case .allowed: return .locate
  case .notAsked: return .ask
  case .denied, .restricted: return .explainAndOpenSettings
  }
}
