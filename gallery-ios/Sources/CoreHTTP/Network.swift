import CoreModel
import CryptoKit
import Foundation
import Network
import Synchronization

/// What the device knows about its network.
public protocol NetworkState: Sendable {
  /// `observer` runs, on whoever notices, when the network the app uses comes, goes or becomes another one.
  func onChange(_ observer: @escaping @Sendable () -> Void)

  var isConnected: Bool { get }

  /// The same on every visit to the same network, as far as that can be told, and current when asked; nil without one.
  func fingerprint() -> String?

  /// What the network in use is.
  var use: NetworkUse { get }

  /// This device has a Tailscale address on a VPN's interface: Tailscale's own addresses then go through its tunnel, which is
  /// encrypted and knows which machine is at the other end, whatever network lies below.
  var isOnTailnet: Bool { get }
}

/// What the system can keep a request away from. `isExpensive` is also somebody's hotspot, `isConstrained` one with low data
/// mode.
public struct NetworkUse: Hashable, Sendable {
  var isCellular: Bool
  var isExpensive: Bool
  var isConstrained: Bool

  static let unknown = NetworkUse(isCellular: true, isExpensive: true, isConstrained: true)

  func and(_ other: NetworkUse) -> NetworkUse {
    NetworkUse(
      isCellular: isCellular && other.isCellular, isExpensive: isExpensive && other.isExpensive,
      isConstrained: isConstrained && other.isConstrained
    )
  }
}

extension NetworkState {
  public var use: NetworkUse { .unknown }
  public var isOnTailnet: Bool { false }
}

/// What tells one network from another without the location permission.
struct NetworkFacts: Hashable, Sendable {
  enum Kind: String, CaseIterable, Sendable { case wifi, cellular, wired, vpn }

  var kinds: Set<Kind> = []
  var gateways: [IPAddress] = []
  /// With the length of their prefix.
  var addresses: [Net] = []

  struct Net: Hashable, Sendable {
    let address: IPAddress
    let length: Int
  }

  var isVPN: Bool { kinds.contains(.vpn) }

  private var details: [String] {
    gateways.filter { $0.isIPv4 || $0.isLinkLocal || $0.bytes[0] & 0xFE == 0xFC }.map { "gw \($0.text)" }
      + addresses.filter(\.address.isIPv4).map { "net \(Self.subnet($0))" }
  }

  /// The same on every visit. Kind of network, gateways (a router's IPv6 link-local address is its own) and subnet; iOS tells
  /// an app no name servers. Under a VPN also those of the networks below it, because the VPN may leave local addresses to
  /// them; a phone network comes and goes beside a Wi-Fi and counts only without one. Addresses a provider changes daily are
  /// left out. Nil when nothing but the kind is known, which tells no two apart.
  ///
  /// What stays equal: two IPv4-only networks with the same router defaults, so an address verified on one counts on the
  /// other; and one network whose router was replaced by one with the same defaults.
  static func fingerprint(_ active: NetworkFacts, below: [NetworkFacts] = []) -> String? {
    let real = active.isVPN ? below.filter { !$0.isVPN } : []
    let still = real.filter { $0.kinds.contains(.wifi) || $0.kinds.contains(.wired) }
    let fixed = still.isEmpty ? real : still
    // A VPN that is all there is to know says nothing about the network its local addresses are on.
    if active.isVPN, !fixed.contains(where: { !$0.details.isEmpty }) { return nil }
    if active.details.isEmpty, !active.isVPN { return nil }
    let parts = ([("", active)] + fixed.map { ("below ", $0) }).flatMap { place, facts in
      facts.details.map { place + $0 } + facts.kinds.map { place + $0.rawValue }
    }
    let digest = SHA256.hash(data: Data(parts.sorted().joined(separator: "|").utf8))
    return digest.prefix(16).map { String(format: "%02x", $0) }.joined()
  }

  static func subnet(_ net: Net) -> String {
    let bits = net.address.bytes.reduce(UInt32(0)) { $0 << 8 | UInt32($1) }
    let mask: UInt32 = net.length == 0 ? 0 : ~UInt32(0) << UInt32(32 - min(net.length, 32))
    return "\(bits & mask)/\(net.length)"
  }
}

/// The network from `NWPathMonitor`, checked against the interfaces each time it is asked for: the path arrives a moment after
/// the network changed, and in that moment there is no network that could be named.
public final class SystemNetwork: NetworkState {
  private struct Seen {
    var path: NWPath?
    /// The networks below a VPN.
    var fixed: [NWInterface.InterfaceType: NWPath] = [:]
    /// Of the interfaces, when the paths came.
    var addresses: [String: [NetworkFacts.Net]] = [:]
    var key: String?
    var observers: [@Sendable () -> Void] = []
  }

  private let seen = Mutex(Seen())
  private let monitor = NWPathMonitor()
  private let below: [(NWInterface.InterfaceType, NWPathMonitor)] = [.wifi, .wiredEthernet, .cellular].map {
    ($0, NWPathMonitor(requiredInterfaceType: $0))
  }
  private let queue = DispatchQueue(label: "network", qos: .userInitiated)

  public init() {
    monitor.pathUpdateHandler = { [weak self] path in self?.update { $0.path = path } }
    monitor.start(queue: queue)
    for (type, monitor) in below {
      monitor.pathUpdateHandler = { [weak self] path in self?.update { $0.fixed[type] = path } }
      monitor.start(queue: queue)
    }
  }

  deinit {
    monitor.cancel()
    below.forEach { $0.1.cancel() }
  }

  public func onChange(_ observer: @escaping @Sendable () -> Void) { seen.withLock { $0.observers.append(observer) } }

  public var isConnected: Bool {
    // Nothing is known for a moment at the start; a request may find out.
    seen.withLock { $0.path.map { $0.status != .unsatisfied } ?? true }
  }

  public func fingerprint() -> String? {
    let now = Self.interfaces()
    return seen.withLock { seen in
      guard let path = seen.path, path.status == .satisfied else { return nil }
      let counts = ([path] + [.wifi, .wiredEthernet].compactMap { seen.fixed[$0] }).compactMap(\.availableInterfaces.first?.name)
      guard counts.allSatisfy({ Self.subnets(now[$0]) == Self.subnets(seen.addresses[$0]) }) else { return nil }
      return Self.fingerprint(seen)
    }
  }

  public var use: NetworkUse {
    seen.withLock { seen in
      guard let path = seen.path, path.status == .satisfied else { return .unknown }
      // Below a VPN, as in the fingerprint: the phone network counts only without another.
      let isFixed = [.wifi, .wiredEthernet].contains { seen.fixed[$0]?.status == .satisfied }
      let isCellular = path.usesInterfaceType(.other) ? !isFixed : path.usesInterfaceType(.cellular)
      return NetworkUse(isCellular: isCellular, isExpensive: path.isExpensive, isConstrained: path.isConstrained)
    }
  }

  public var isOnTailnet: Bool {
    Self.interfaces().contains { name, nets in name.hasPrefix("utun") && nets.contains { $0.address.isTailscale } }
  }

  private func update(_ change: (inout Seen) -> Void) {
    let observers = seen.withLock { seen -> [@Sendable () -> Void] in
      change(&seen)
      seen.addresses = Self.interfaces()
      let status = seen.path.map { "\($0.status)" } ?? ""
      let key = status + (Self.fingerprint(seen) ?? "") + (seen.path?.availableInterfaces.first?.name ?? "")
      defer { seen.key = key }
      return key == seen.key ? [] : seen.observers
    }
    observers.forEach { $0() }
  }

  private static func fingerprint(_ seen: Seen) -> String? {
    guard let path = seen.path, path.status == .satisfied else { return nil }
    let active = facts(path, seen.addresses)
    let fixed = seen.fixed.values.filter { $0.status == .satisfied }.map { facts($0, seen.addresses) }
    return NetworkFacts.fingerprint(active, below: active.isVPN ? fixed : [])
  }

  private static func subnets(_ nets: [NetworkFacts.Net]?) -> Set<String> { Set((nets ?? []).map(NetworkFacts.subnet)) }

  private static func facts(_ path: NWPath, _ addresses: [String: [NetworkFacts.Net]]) -> NetworkFacts {
    var facts = NetworkFacts()
    if path.usesInterfaceType(.wifi) { facts.kinds.insert(.wifi) }
    if path.usesInterfaceType(.cellular) { facts.kinds.insert(.cellular) }
    if path.usesInterfaceType(.wiredEthernet) { facts.kinds.insert(.wired) }
    if path.usesInterfaceType(.other) { facts.kinds.insert(.vpn) }
    facts.gateways = path.gateways.compactMap { endpoint in
      guard case let .hostPort(host, _) = endpoint else { return nil }
      switch host {
      case let .ipv4(address): return IPAddress(bytes: [UInt8](address.rawValue))
      case let .ipv6(address): return IPAddress(bytes: [UInt8](address.rawValue))
      default: return nil
      }
    }
    // What carries the traffic is named first; the rest is only there.
    facts.addresses = path.availableInterfaces.first.flatMap { addresses[$0.name] } ?? []
    return facts
  }

  /// IPv4 addresses by interface, as they are now.
  private static func interfaces() -> [String: [NetworkFacts.Net]] {
    var first: UnsafeMutablePointer<ifaddrs>?
    guard getifaddrs(&first) == 0 else { return [:] }
    defer { freeifaddrs(first) }
    var found: [String: [NetworkFacts.Net]] = [:]
    var next = first
    while let entry = next?.pointee {
      next = entry.ifa_next
      guard let address = entry.ifa_addr, address.pointee.sa_family == UInt8(AF_INET), let mask = entry.ifa_netmask,
            entry.ifa_flags & UInt32(IFF_UP) != 0 else { continue }
      let bytes = address.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { withUnsafeBytes(of: $0.pointee.sin_addr) { Array($0) } }
      let bits = mask.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { $0.pointee.sin_addr.s_addr.nonzeroBitCount }
      found[String(cString: entry.ifa_name), default: []].append(.init(address: IPAddress(bytes: bytes), length: bits))
    }
    return found
  }
}

/// Every address a name server has for a name.
public typealias Resolve = @Sendable (String) async throws -> [IPAddress]

public let systemResolve: Resolve = { host in
  if let address = IPAddress(host) { return [address] }
  return try await withCheckedThrowingContinuation { done in
    DispatchQueue.global(qos: .userInitiated).async {
      var hints = addrinfo()
      hints.ai_socktype = SOCK_STREAM
      var list: UnsafeMutablePointer<addrinfo>?
      guard getaddrinfo(host, nil, &hints, &list) == 0 else { return done.resume(throwing: URLError(.cannotFindHost)) }
      defer { freeaddrinfo(list) }
      var found: [IPAddress] = []
      var next = list
      while let entry = next?.pointee {
        next = entry.ai_next
        guard let address = entry.ai_addr else { continue }
        if entry.ai_family == AF_INET {
          found.append(IPAddress(bytes: address.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { withUnsafeBytes(of: $0.pointee.sin_addr) { Array($0) } }))
        } else if entry.ai_family == AF_INET6 {
          found.append(IPAddress(bytes: address.withMemoryRebound(to: sockaddr_in6.self, capacity: 1) { withUnsafeBytes(of: $0.pointee.sin6_addr) { Array($0) } }))
        }
      }
      found.isEmpty ? done.resume(throwing: URLError(.cannotFindHost)) : done.resume(returning: found)
    }
  }
}

/// Whether the user has not let this app use the local network, which is why `server` did not answer.
public typealias LocalNetworkDenied = @Sendable (_ server: ServerURL) async -> Bool

public let systemLocalNetworkDenied: LocalNetworkDenied = { server in
  guard let port = NWEndpoint.Port(rawValue: UInt16(clamping: server.port)) else { return false }
  let connection = NWConnection(host: .init(server.host), port: port, using: .tcp)
  defer { connection.cancel() }
  return await withCheckedContinuation { done in
    let finished = Mutex(false)
    @Sendable func finish(_ denied: Bool) {
      if finished.withLock({ was in defer { was = true }; return !was }) { done.resume(returning: denied) }
    }
    connection.stateUpdateHandler = { state in
      switch state {
      case .waiting, .failed, .cancelled: finish(connection.currentPath?.unsatisfiedReason == .localNetworkDenied)
      case .ready: finish(false)
      default: break
      }
    }
    connection.start(queue: .global(qos: .userInitiated))
    DispatchQueue.global().asyncAfter(deadline: .now() + 1) { finish(connection.currentPath?.unsatisfiedReason == .localNetworkDenied) }
  }
}
