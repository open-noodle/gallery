import CoreAPI

extension ServerVersion {
  public enum Part: Sendable { case major, minor, patch, prerelease }

  /// The first part the two differ in.
  public func difference(to other: ServerVersion) -> Part? {
    if major != other.major { return .major }
    if minor != other.minor { return .minor }
    if patch != other.patch { return .patch }
    return prerelease != other.prerelease ? .prerelease : nil
  }
}

/// What the account sheet says about versions (`server_info.provider.dart`).
public enum VersionNotice: Hashable, Sendable {
  case appOutOfDate, serverOutOfDate, unknown

  /// `newest` is the newest release of the server that the server has heard of, which it only says while its administrator lets
  /// it look. `newestApp` is the newest release of this app, nil while nothing says: the two are released apart, so a server
  /// ahead of the app does not mean that a newer app exists.
  public init?(_ facts: ServerFacts, newest: ServerVersion?, app: ServerVersion, newestApp: ServerVersion? = nil, isAdmin: Bool) {
    // Unknown when the server says other things. Before it says any it is only not read yet, or cannot be reached.
    guard let server = facts.version else {
      if facts.features == nil, facts.config == nil { return nil }
      self = .unknown
      return
    }
    // Only of a release there is. A server behind the app is not enough: the apps are released apart from it, so there may be
    // nothing newer to install.
    if let newest, server < newest {
      // Only who can update the server is told.
      guard isAdmin else { return nil }
      self = .serverOutOfDate
    } else if app < server, app.difference(to: server) != .patch, let newestApp, app < newestApp {
      self = .appOutOfDate
    } else {
      return nil
    }
  }
}
