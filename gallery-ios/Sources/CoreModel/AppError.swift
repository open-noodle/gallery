/// Every failure a screen or a backup reason can name.
public enum AppError: Error, Sendable {
  /// No network at all.
  case offline
  /// There is a network, but the server does not answer, or answers with a server error.
  case unreachable
  /// The server is on the local network and the user denied access to it.
  case localNetworkNotAllowed
  /// The server's address is a private plain http one, and the user has not approved this network yet.
  case unverifiedNetwork
  case unauthorized
  case forbidden
  /// It existed and does not any more, or this user never could see it.
  case gone
  /// The server is too old, or is stock Immich and this is a Gallery feature.
  case unsupported
  case quota
  /// The server rejected the request; the text is the server's own wording, in its language.
  case validation(String?)
  /// Ours to fix. The cause goes to the log, never to the screen.
  case bug(any Error)
}
