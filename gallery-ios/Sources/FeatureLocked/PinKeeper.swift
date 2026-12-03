import CoreAPI
import CoreModel
import Foundation
import LocalAuthentication
import Security

public enum BiometricsState: Hashable, Sendable {
  /// No Face ID or Touch ID that an item can be tied to, or nobody enrolled.
  case none
  case off
  case on
}

public enum SavedPin: Hashable, Sendable { case done, cancelled, lockedOut, unavailable, failed }

public enum ReadPin: Hashable, Sendable {
  case pin(PinCode)
  case cancelled
  /// A face or finger was enrolled, or all were removed, since it was kept: the item is gone, and with it the PIN.
  case changed
  case lockedOut
  case failed
}

/// The PIN kept for Face ID or Touch ID (30.2), and nothing else of it. Opening with it only sends the PIN that already opened
/// the folder once; the server decides as it does for a typed one. Asking shows the system's question.
public protocol PinKeeper: Sendable {
  func state() -> BiometricsState
  func save(_ pin: PinCode) async -> SavedPin
  func read() async -> ReadPin
  func forget()
}

/// What the keychain and the system's biometrics are asked, so that a test can see every query.
public struct KeychainCalls: Sendable {
  public var add: @Sendable ([CFString: Any]) -> OSStatus
  public var copy: @Sendable ([CFString: Any]) -> (OSStatus, Data?)
  public var delete: @Sendable ([CFString: Any]) -> OSStatus
  /// Whether Face ID or Touch ID can be asked now, and if not, whether because of too many failures.
  public var biometrics: @Sendable () -> (available: Bool, lockedOut: Bool)
  /// Asks for a face or a finger, with the reason shown; nil when it was given, else why not.
  public var confirm: @Sendable (_ reason: String) async -> ReadPin?

  public init(
    add: @escaping @Sendable ([CFString: Any]) -> OSStatus, copy: @escaping @Sendable ([CFString: Any]) -> (OSStatus, Data?),
    delete: @escaping @Sendable ([CFString: Any]) -> OSStatus, biometrics: @escaping @Sendable () -> (available: Bool, lockedOut: Bool),
    confirm: @escaping @Sendable (String) async -> ReadPin?
  ) {
    self.add = add
    self.copy = copy
    self.delete = delete
    self.biometrics = biometrics
    self.confirm = confirm
  }

  public static let system = KeychainCalls(
    add: { SecItemAdd($0 as CFDictionary, nil) },
    copy: { query in
      var found: CFTypeRef?
      let status = SecItemCopyMatching(query as CFDictionary, &found)
      return (status, found as? Data)
    },
    delete: { SecItemDelete($0 as CFDictionary) },
    biometrics: {
      var error: NSError?
      let can = LAContext().canEvaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, error: &error)
      return (can, (error as? LAError)?.code == .biometryLockout)
    },
    confirm: { reason in
      do {
        return try await LAContext().evaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, localizedReason: reason) ? nil : .failed
      } catch let error as LAError {
        switch error.code {
        case .userCancel, .appCancel, .systemCancel, .userFallback: return .cancelled
        case .biometryLockout: return .lockedOut
        default: return .failed
        }
      } catch {
        return .failed
      }
    }
  )
}

/// The PIN in the keychain behind `.biometryCurrentSet`, on this device only and only while it has a passcode: a face or finger
/// enrolled later does not release it, nor does the device's passcode, and it is in no backup. One item per account, removed at
/// sign-out, when the PIN changes or is reset elsewhere, and when the user turns it off.
public struct KeychainPinKeeper: PinKeeper {
  private let service: String
  private let group: String?
  private let account: @Sendable () -> String?
  private let reason: @Sendable () -> String
  private let calls: KeychainCalls

  /// `service` and `group` are those of the app's other secrets, so that a fresh install and a reset wipe it too. `account` is
  /// whose PIN it is, nil while nobody is signed in. `reason` is what the system's question says.
  public init(
    service: String, group: String?, account: @escaping @Sendable () -> String?, reason: @escaping @Sendable () -> String,
    calls: KeychainCalls = .system
  ) {
    self.service = service
    self.group = group
    self.account = account
    self.reason = reason
    self.calls = calls
  }

  public func state() -> BiometricsState {
    let now = calls.biometrics()
    guard now.available || now.lockedOut, var look = query() else { return .none }
    // Whether it is there, without asking for a face: an item that needs one answers that it would.
    let context = LAContext()
    context.interactionNotAllowed = true
    look[kSecUseAuthenticationContext] = context
    let (status, _) = calls.copy(look)
    return status == errSecSuccess || status == errSecInteractionNotAllowed ? .on : .off
  }

  public func save(_ pin: PinCode) async -> SavedPin {
    guard var item = query() else { return .failed }
    let now = calls.biometrics()
    if now.lockedOut { return .lockedOut }
    guard now.available else { return .unavailable }
    // Whoever turns it on shows it works for them, as Android's prompt does.
    switch await calls.confirm(reason()) {
    case nil: break
    case .cancelled?: return .cancelled
    case .lockedOut?: return .lockedOut
    default: return .failed
    }
    guard let access = Self.access() else { return .failed }
    forget()
    item[kSecValueData] = Data(pin.digitsForServer.utf8)
    item[kSecAttrAccessControl] = access
    return calls.add(item) == errSecSuccess ? .done : .failed
  }

  public func read() async -> ReadPin {
    guard var look = query() else { return .failed }
    if calls.biometrics().lockedOut { return .lockedOut }
    let context = LAContext()
    context.localizedReason = reason()
    look[kSecReturnData] = true
    look[kSecUseAuthenticationContext] = context
    let (status, data) = await Task.detached { [calls, look = Box(look)] in calls.copy(look.value) }.value
    switch status {
    case errSecSuccess:
      guard let data, let pin = PinCode(String(decoding: data, as: UTF8.self)) else {
        forget()
        return .failed
      }
      return .pin(pin)
    case errSecUserCanceled: return .cancelled
    // `.biometryCurrentSet`: the set of faces or fingers changed, and the item cannot be had any more.
    case errSecItemNotFound, errSecInvalidData:
      forget()
      return .changed
    case errSecAuthFailed: return calls.biometrics().lockedOut ? .lockedOut : .failed
    default: return .failed
    }
  }

  public func forget() {
    guard let query = query() else { return }
    _ = calls.delete(query)
  }

  /// Nil while nobody is signed in.
  func query() -> [CFString: Any]? {
    guard let account = account() else { return nil }
    var query: [CFString: Any] = [
      kSecClass: kSecClassGenericPassword, kSecAttrService: service, kSecAttrAccount: "locked-pin.\(account)",
      kSecUseDataProtectionKeychain: true, kSecAttrSynchronizable: false,
    ]
    if let group { query[kSecAttrAccessGroup] = group }
    return query
  }

  /// On this device only, and only while it has a passcode: no backup, no other device, gone with the passcode.
  nonisolated(unsafe) static let accessible = kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly
  /// A face or finger enrolled now: one enrolled later does not release it, nor does the passcode.
  static let flags: SecAccessControlCreateFlags = .biometryCurrentSet

  static func access() -> SecAccessControl? { SecAccessControlCreateWithFlags(nil, accessible, flags, nil) }
}

/// A query crosses to the keychain's thread; nobody changes it there.
private struct Box: @unchecked Sendable {
  let value: [CFString: Any]
  init(_ value: [CFString: Any]) { self.value = value }
}
