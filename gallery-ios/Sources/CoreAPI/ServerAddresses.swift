import Foundation

/// `address` as it may be shown: without user name and password.
public struct KnownAddress: Hashable, Sendable {
  public let id: Int
  public let address: String
  public init(id: Int, address: String) {
    self.id = id
    self.address = address
  }
}

/// Where the account's server is reached from where (Flutter's automatic URL switching). On the Wi-Fi called `wifi` through
/// `local`, elsewhere through the first of `external` that answers. `disclosed`: the user agreed to the app reading the name of
/// the Wi-Fi.
public struct AddressSettings: Hashable, Sendable {
  public var enabled = false
  public var disclosed = false
  public var wifi: String?
  public var local: KnownAddress?
  public var external: [KnownAddress] = []

  public init(enabled: Bool = false, disclosed: Bool = false, wifi: String? = nil, local: KnownAddress? = nil, external: [KnownAddress] = []) {
    self.enabled = enabled
    self.disclosed = disclosed
    self.wifi = wifi
    self.local = local
    self.external = external
  }
}

/// What is known of a `KnownAddress`, from here and now.
public enum AddressCheck: Hashable, Sendable {
  case unchecked, checking
  /// This account's server answered there.
  case works
  case unreachable, handshake, notAServer
  /// The server is on the local network and the user has not let this app use it.
  case localNetworkDenied
  /// A server, and not this account's.
  case anotherServer
  /// A plain http address that was not used on this network before. Nothing is sent to it before the user checks it here.
  case newNetwork
  /// Questions: only the user can say yes, by `ServerAddresses.check` again with this as its answer.
  case plainHTTP(server: String)
  case redirect(from: String, to: String)

  public var isQuestion: Bool {
    switch self {
    case .plainHTTP, .redirect: true
    default: false
    }
  }
}

/// The addresses of the account's server and the choice between them. Belongs to the session: signing out clears it, the
/// server's end of the session does not. An address is kept whether it answers now or not; nothing secret is sent to it
/// before it did.
public protocol ServerAddresses: Sendable {
  var settings: LiveValue<AddressSettings> { get }
  /// By `KnownAddress.id`; none is `.unchecked`. Of this process.
  var checks: LiveValue<[Int: AddressCheck]> { get }

  /// Turning it on looks for the best address at once, if the user agreed. Off goes back to where the user signed in.
  func setEnabled(_ on: Bool) async
  func disclose() async
  func setWifi(_ name: String) async
  /// What `text` is when it is saved, for showing. Nil for what is no address.
  func addressOf(_ text: String) -> String?
  /// Whose headers these would be.
  func originOf(_ id: Int) -> String?
  /// Nil removes it. The id of the address; nil where `text` is none, or it could not be saved.
  @discardableResult func setLocal(_ text: String?) async -> Int?
  @discardableResult func addExternal(_ text: String) async -> Int?
  /// An unchanged `text` keeps what is not shown of it. False where it could not be saved.
  @discardableResult func changeExternal(_ id: Int, _ text: String) async -> Bool
  func removeExternal(_ id: Int) async
  func moveExternal(_ id: Int, to: Int) async
  /// The user, here and now, wants the address used. `yes` answers the question that came of it before.
  func check(_ id: Int, yes: AddressCheck?) async
  /// The Wi-Fi and the server in use now become `wifi` and `local`. False when the name of the Wi-Fi cannot be read.
  @discardableResult func useCurrent() async -> Bool
}

/// The name of the Wi-Fi this device is on. Nil without one, or where the system does not say.
public protocol WifiName: Sendable {
  func read() async -> String?
}
