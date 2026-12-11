/// Why the app could not start, as far as the user can do something about it: the failure screen says what to try (B14).
public enum StartupProblem: Hashable, Sendable {
  /// The keychain refused: the device's keychain is in trouble, or the build lacks its keychain entitlement (-34018).
  case keychain
  /// No room left on the device.
  case storageFull
  /// Anything else, said as it is.
  case other
}
