import Foundation

/// An http or https address in one form only: the host in lower-case ASCII, the port always said. What is sent is built from
/// these parts, so what was checked is where it goes.
public struct ServerURL: Hashable, Sendable {
  public var isHTTPS: Bool
  /// Without brackets.
  public var host: String
  public var port: Int
  /// Of a proxy in front of the server.
  public var user = ""
  public var password = ""
  /// Encoded, starts with a slash.
  public var path: String
  /// Encoded.
  public var query: String?

  /// The longest path of an address that is kept and shown.
  package static let longestPath = 500

  /// Nil for what is not one.
  public init?(_ text: String) {
    guard text.utf8.count <= 8_192, let parts = URLComponents(string: text), let host = Self.checked(parts.encodedHost) else { return nil }
    switch parts.scheme?.lowercased() {
    case "http": isHTTPS = false
    case "https": isHTTPS = true
    default: return nil
    }
    self.host = host
    port = parts.port ?? (isHTTPS ? 443 : 80)
    guard (1...65535).contains(port) else { return nil }
    user = parts.user ?? ""
    password = parts.password ?? ""
    path = parts.percentEncodedPath.isEmpty ? "/" : parts.percentEncodedPath
    query = parts.percentEncodedQuery
    guard !path.split(separator: "/").contains(where: { $0 == "." || $0 == ".." }) else { return nil }
  }

  private static func checked(_ encoded: String?) -> String? {
    guard var host = encoded?.lowercased(), !host.isEmpty else { return nil }
    if host.hasPrefix("["), host.hasSuffix("]") {
      host = String(host.dropFirst().dropLast())
      // With a zone it is an address of one interface, which a URL cannot be trusted to name.
      return IPAddress(host) == nil || host.contains("%") ? nil : host
    }
    let labels = (host.hasSuffix(".") ? String(host.dropLast()) : host).split(separator: ".", omittingEmptySubsequences: false)
    let fits = labels.allSatisfy { label in
      (1...63).contains(label.utf8.count)
        && label.utf8.allSatisfy { (0x61...0x7A).contains($0) || (0x30...0x39).contains($0) || $0 == 0x2D || $0 == 0x5F }
    }
    return fits && host.utf8.count <= 254 ? host : nil
  }

  // MARK: Where it goes

  private var authority: String { host.contains(":") ? "[\(host)]" : host }
  private var isDefaultPort: Bool { port == (isHTTPS ? 443 : 80) }
  private var scheme: String { isHTTPS ? "https" : "http" }

  /// What credentials belong to: scheme, host and port.
  public var origin: String { "\(scheme)://\(authority):\(port)" }

  /// Without user name and password.
  public var clean: ServerURL {
    var copy = self
    copy.user = ""
    copy.password = ""
    return copy
  }

  /// With user name and password, so that it can be read back.
  public var text: String {
    let name = user.isEmpty && password.isEmpty ? "" : "\(Self.encode(user))\(password.isEmpty ? "" : ":" + Self.encode(password))@"
    return "\(scheme)://\(name)\(authority)\(isDefaultPort ? "" : ":\(port)")\(path)\(query.map { "?" + $0 } ?? "")"
  }

  /// What a request is made for. Never with user name and password.
  var url: URL? { URL(string: clean.text) }

  public func sameOrigin(_ other: ServerURL) -> Bool { origin == other.origin }

  /// This server over https: the same host, on the same port or on 443 instead of 80.
  func isSecured(by other: ServerURL) -> Bool {
    !isHTTPS && other.isHTTPS && host == other.host && (port == other.port || (port == 80 && other.port == 443))
  }

  /// `other` is this address over https, and nothing else.
  func isUpgraded(by other: ServerURL) -> Bool {
    guard isSecured(by: other) else { return false }
    var up = clean
    up.isHTTPS = true
    up.port = other.port
    return up == other
  }

  var upgraded: ServerURL {
    var up = self
    up.isHTTPS = true
    if port == 80 { up.port = 443 }
    return up
  }

  /// This machine by definition, not by what a name server says.
  public var isLoopback: Bool { host == "localhost" || IPAddress(host)?.isLoopback == true }

  /// How an address is shown: the host in its own script, without user name, password and the `/api` every endpoint ends in.
  public var forDisplay: String { shown(host.contains(":") ? authority : (URLComponents(string: "https://\(host)")?.host ?? host)) }

  /// The same with the host as machines read it, for an address that somebody else named: many scripts have letters that look
  /// alike.
  public var inASCII: String { shown(authority) }

  private func shown(_ shown: String) -> String {
    var rest = path.hasSuffix("/") ? String(path.dropLast()) : path
    if rest.hasSuffix("/api") { rest.removeLast(4) }
    return "\(scheme)://\(shown)\(isDefaultPort ? "" : ":\(port)")\(rest)"
  }


  // MARK: Building

  /// Each segment is encoded here.
  public func appending(_ segments: [String], query: [(String, [String])] = []) -> ServerURL {
    var copy = self
    copy.path = (path.hasSuffix("/") ? String(path.dropLast()) : path) + segments.map { "/" + Self.segment($0) }.joined()
    let pairs = query.flatMap { name, values in values.map { "\(Self.encode(name))=\(Self.encode($0))" } }
    copy.query = pairs.isEmpty ? nil : pairs.joined(separator: "&")
    return copy
  }

  func with(path: String) -> ServerURL {
    var copy = self
    copy.path = path
    copy.query = nil
    return copy
  }

  /// Where a `Location` points, seen from here.
  func resolve(_ location: String) -> ServerURL? {
    guard let url, let there = URL(string: location, relativeTo: url)?.absoluteString else { return nil }
    return ServerURL(String(there.prefix { $0 != "#" }))
  }

  private static func segment(_ text: String) -> String {
    // Nothing that walks up the path.
    if text == "." || text == ".." { return text.replacingOccurrences(of: ".", with: "%2E") }
    return text.addingPercentEncoding(withAllowedCharacters: segmentCharacters) ?? ""
  }

  static func encode(_ text: String) -> String { text.addingPercentEncoding(withAllowedCharacters: unreserved) ?? "" }

  private static let unreserved = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")
  private static let segmentCharacters = unreserved.union(CharacterSet(charactersIn: "!$&'()*+,;=:@"))
}

/// Printing or dumping it shows no user name or password.
extension ServerURL: CustomStringConvertible, CustomReflectable {
  public var description: String { clean.text }
  public var customMirror: Mirror { Mirror(self, children: ["text": clean.text]) }
}

/// A server address as a user types it. `https` when no scheme is given, and then plain http after it (spec 4.6): a server on
/// a home network often has no certificate, and the warning before credentials says what that means.
public struct ServerAddress: Hashable, Sendable {
  public let url: ServerURL
  /// The same address over plain http, tried when `url` cannot be reached or fails its handshake. Only where no scheme was
  /// typed, and never with a user name or password: those were typed for the encrypted address.
  public let withoutTLS: ServerURL?

  init(url: ServerURL, withoutTLS: ServerURL? = nil) {
    self.url = url
    self.withoutTLS = withoutTLS
  }

  public static func parse(_ text: String) -> ServerAddress? {
    var typed = text.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !typed.isEmpty else { return nil }
    let hasScheme = typed.contains("://")
    if !hasScheme { typed = "https://" + typed }
    while typed.hasSuffix("/") { typed.removeLast() }
    let shown = String(typed.prefix { $0 != "#" })
    guard var url = ServerURL(shown) else { return nil }
    url.query = nil
    guard !hasScheme, url.user.isEmpty, url.password.isEmpty else { return ServerAddress(url: url) }
    var plain = url
    plain.isHTTPS = false
    // A port that was not typed is each scheme's own.
    if URLComponents(string: shown)?.port == nil { plain.port = 80 }
    return ServerAddress(url: url, withoutTLS: plain)
  }
}

/// An IPv4 or IPv6 address, by its bytes.
public struct IPAddress: Hashable, Sendable {
  public let bytes: [UInt8]

  init(bytes: [UInt8]) { self.bytes = bytes }

  /// Nil for anything but the full form: what `getaddrinfo` would read into "127.1" is for it to say.
  public init?(_ text: String) {
    var four = in_addr(), six = in6_addr()
    if inet_pton(AF_INET, text, &four) == 1 {
      bytes = withUnsafeBytes(of: &four) { Array($0) }
    } else if inet_pton(AF_INET6, text, &six) == 1 {
      bytes = withUnsafeBytes(of: &six) { Array($0) }
    } else {
      return nil
    }
  }

  public var isIPv4: Bool { bytes.count == 4 }

  /// As it stands in a URL.
  var text: String {
    if isIPv4 { return bytes.map(String.init).joined(separator: ".") }
    return stride(from: 0, to: 16, by: 2).map { String(UInt16(bytes[$0]) << 8 | UInt16(bytes[$0 + 1]), radix: 16) }.joined(separator: ":")
  }

  /// The IPv4 address an IPv6 one stands for on this device.
  private var mapped: IPAddress? {
    guard bytes.count == 16, Array(bytes[0..<12]) == [0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xFF, 0xFF] else { return nil }
    return IPAddress(bytes: Array(bytes[12...]))
  }

  /// The IPv4 address somebody on the way makes of it: a network that has no IPv4 (64:ff9b::/96), 6to4, and the oldest form.
  private var inner: IPAddress? {
    guard bytes.count == 16 else { return nil }
    if bytes[0] == 0x20, bytes[1] == 0x02 { return IPAddress(bytes: Array(bytes[2..<6])) }
    let head = Array(bytes[0..<12])
    let old = head.allSatisfy { $0 == 0 } && !bytes[12...14].allSatisfy { $0 == 0 }
    return old || head == [0, 0x64, 0xFF, 0x9B, 0, 0, 0, 0, 0, 0, 0, 0] ? IPAddress(bytes: Array(bytes[12...])) : mapped
  }

  var isLoopback: Bool {
    if let mapped { return mapped.isLoopback }
    return isIPv4 ? bytes[0] == 127 : bytes == [UInt8](repeating: 0, count: 15) + [1]
  }

  var isLinkLocal: Bool { isIPv4 ? bytes[0] == 169 && bytes[1] == 254 : bytes[0] == 0xFE && bytes[1] & 0xC0 == 0x80 }

  /// Reachable on one network only: RFC 1918, carrier-grade NAT, link-local, unique local, loopback.
  public var isPrivate: Bool {
    if let inner { return inner.isPrivate }
    if isLoopback || isLinkLocal { return true }
    if isIPv4 {
      switch bytes[0] {
      case 0, 10: return true
      case 100: return (64...127).contains(bytes[1])
      case 172: return (16...31).contains(bytes[1])
      case 192: return bytes[1] == 168
      default: return false
      }
    }
    // What a network's own translator makes addresses of (RFC 8215), unique local, the old site-local, and no address at all.
    if Array(bytes[0..<6]) == [0, 0x64, 0xFF, 0x9B, 0, 1] { return true }
    return bytes[0] & 0xFE == 0xFC || (bytes[0] == 0xFE && bytes[1] & 0xC0 == 0xC0) || bytes.allSatisfy { $0 == 0 }
  }

  /// One of the addresses Tailscale gives its machines: 100.64.0.0/10 and fd7a:115c:a1e0::/48. The first is also a phone
  /// network's own (carrier-grade NAT), so it says something only together with `NetworkState.isOnTailnet`.
  var isTailscale: Bool {
    isIPv4 ? bytes[0] == 100 && (64...127).contains(bytes[1]) : Array(bytes[0..<6]) == [0xFD, 0x7A, 0x11, 0x5C, 0xA1, 0xE0]
  }
}

private let privateSuffixes = [".local", ".localdomain", ".lan", ".home", ".internal", ".home.arpa", ".localhost", ".fritz.box"]

/// A name that only means something on one network, or an address of one.
func isPrivateHost(_ host: String) -> Bool {
  if let address = IPAddress(host) { return address.isPrivate }
  let name = host.hasSuffix(".") ? String(host.dropLast()) : host
  return !name.contains(".") || privateSuffixes.contains { name.hasSuffix($0) }
}
