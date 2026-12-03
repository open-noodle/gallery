import CoreModel
import Foundation

/// The system's half of the upload extension (9c): whether the system calls it. PhotoKit's, so the app implements it.
public protocol UploadExtensionSwitch: Sendable {
  /// This system has the extension's form of it (iOS 27).
  var isAvailable: Bool { get }
  var isEnabled: Bool { get }
  /// Whether the system was told to wait for a network that costs nothing.
  var preventsExpensiveNetwork: Bool? { get }
  /// Also when it is enabled already: then only the network option changes.
  func enable(preventsExpensiveNetwork: Bool) throws
  func disable() throws
  /// Every job the system has not finished, as on sign-out: the server ends nothing that was handed to it.
  func cancelAll() async
}

/// Whether new photos go while the app is closed, and why not, for the backup screen.
public enum UploadExtensionState: Hashable, Sendable {
  /// Not offered in this build, or nothing to say now (signed out, backup off: the screen says so itself).
  case none
  case on
  /// iOS before 27.
  case oldSystem
  /// The server does not take a bare file (an older Gallery, stock Immich).
  case oldServer
  /// Only over https, without client certificate or a password in the address; the share extension's rule.
  case cannotSendHere
}

/// The upload extension does nothing (tests, a build without it).
public struct NoUploadExtension: UploadExtensionSwitch {
  public init() {}
  public var isAvailable: Bool { false }
  public var isEnabled: Bool { false }
  public var preventsExpensiveNetwork: Bool? { nil }
  public func enable(preventsExpensiveNetwork _: Bool) throws {}
  public func disable() throws {}
  public func cancelAll() async {}
}
