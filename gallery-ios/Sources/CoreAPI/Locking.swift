import CoreModel

/// The locked folder's PIN (30.1). It is sent to the server and to nothing else: it never prints, never reflects, and nothing
/// keeps it but the keychain behind a finger or a face, when the user asks for that (30.2).
public struct PinCode: Hashable, Sendable, CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
  /// What the server takes (`/^\d{6}$/`).
  public static let length = 6

  private let digits: String

  /// Nil for anything but six digits 0 to 9: the server would call it a mistake and not a wrong PIN.
  public init?(_ text: String) {
    guard text.utf8.count == Self.length, text.utf8.allSatisfy({ (0x30...0x39).contains($0) }) else { return nil }
    digits = text
  }

  /// For the request body and the keychain, the two places it goes. Lint holds every other use.
  public var digitsForServer: String { digits }

  public var description: String { "<pin>" }
  public var debugDescription: String { "<pin>" }
  public var customMirror: Mirror { Mirror(self, children: [], displayStyle: .struct) }
}

/// What the server says about the account's PIN. `hasPassword`: only a password resets a forgotten PIN.
public struct PinFacts: Hashable, Sendable {
  public var hasPin: Bool
  public var hasPassword: Bool

  public init(hasPin: Bool, hasPassword: Bool) {
    self.hasPin = hasPin
    self.hasPassword = hasPassword
  }
}

/// The server's answer to a PIN or a password. It takes any number of wrong ones and says nothing else about them.
public enum PinAnswer: Hashable, Sendable {
  case done
  /// The PIN, or the password, is another one.
  case wrong
  /// There is none (any more): it was reset elsewhere.
  case noPin
  /// There is one already: it was made elsewhere.
  case hasPin
  case failed(AppError.Kind)
}

extension AppError {
  /// An error without its cause, to compare and to keep.
  public enum Kind: Hashable, Sendable {
    case offline, unreachable, localNetworkNotAllowed, unverifiedNetwork, unauthorized, forbidden, gone, unsupported, quota
    case validation, bug

    /// Nothing gets through to the server now.
    public var isServerAway: Bool { [.offline, .unreachable, .localNetworkNotAllowed, .unverifiedNetwork].contains(self) }
  }

  public var kind: Kind {
    switch self {
    case .offline: .offline
    case .unreachable: .unreachable
    case .localNetworkNotAllowed: .localNetworkNotAllowed
    case .unverifiedNetwork: .unverifiedNetwork
    case .unauthorized: .unauthorized
    case .forbidden: .forbidden
    case .gone: .gone
    case .unsupported: .unsupported
    case .quota: .quota
    case .validation: .validation
    case .bug: .bug
    }
  }
}

/// Whether locked photos may be seen now (30). It begins closed in every process, also where the server still holds the
/// session elevated, and only the PIN opens it. Leaving, the background, the server going away, the session ending and a
/// quarter of an hour without a touch close it: at once here, and on the server as soon as that can be told.
public protocol LockedFolderPort: AnyObject, Sendable {
  var isOpen: LiveValue<Bool> { get }

  /// Throws `AppError`; `.unsupported` for a server that has no such folder.
  func facts() async throws -> PinFacts
  func create(_ pin: PinCode) async -> PinAnswer
  func change(_ pin: PinCode, to: PinCode) async -> PinAnswer
  /// Takes the PIN away with the account's password, which locks every session of the user's.
  func reset(password: String) async -> PinAnswer
  /// Open once the server agreed, unless it was closed meanwhile.
  func open(_ pin: PinCode) async -> PinAnswer
  /// At once here; the server is told as soon as it can be, also after this process has ended.
  func close()
  /// Somebody is using it.
  func touched()
  /// Something in it could not be had: the server may have closed it.
  func check()
}
