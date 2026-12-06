import Foundation

/// A server id. Two words, because a library holds hundreds of thousands of them in arrays.
public struct RemoteId: Hashable, Sendable {
  public let high: UInt64
  public let low: UInt64

  public init(high: UInt64, low: UInt64) {
    self.high = high
    self.low = low
  }

  /// Nil for anything but a full UUID.
  public init?(_ text: String) {
    guard text.utf8.count == 36, let uuid = UUID(uuidString: text) else { return nil }
    let b = uuid.uuid
    func word(_ bytes: [UInt8]) -> UInt64 { bytes.reduce(0) { $0 << 8 | UInt64($1) } }
    high = word([b.0, b.1, b.2, b.3, b.4, b.5, b.6, b.7])
    low = word([b.8, b.9, b.10, b.11, b.12, b.13, b.14, b.15])
  }
}

extension RemoteId: CustomStringConvertible {
  public var description: String {
    var hex = Array(Self.hex(high) + Self.hex(low))
    for at in [20, 16, 12, 8] { hex.insert("-", at: at) }
    return String(hex)
  }

  private static func hex(_ value: UInt64) -> String {
    let text = String(value, radix: 16)
    return String(repeating: "0", count: 16 - text.count) + text
  }
}

extension RemoteId: Codable {
  public init(from decoder: any Decoder) throws {
    let box = try decoder.singleValueContainer()
    guard let id = RemoteId(try box.decode(String.self)) else {
      throw DecodingError.dataCorruptedError(in: box, debugDescription: "not a UUID")
    }
    self = id
  }

  public func encode(to encoder: any Encoder) throws {
    var box = encoder.singleValueContainer()
    try box.encode(description)
  }
}

/// A photo in the library of this device: its local identifier. It does not survive a move to another device.
public struct DeviceKey: Hashable, Codable, Sendable {
  public let localIdentifier: String
  public init(_ localIdentifier: String) { self.localIdentifier = localIdentifier }
}

/// Identity of a row on screen. A row gets it when it is first stored and keeps it when a device photo turns out to be,
/// or becomes, a server one. The database decides how it is made.
public struct RowKey: Hashable, Codable, Sendable {
  public let high: Int64
  public let low: Int64
  public init(high: Int64 = 0, low: Int64) {
    self.high = high
    self.low = low
  }

  /// A photo only the server's answer named, such as a search result this device has no row of: its id itself. No row of the
  /// database has a high half of its own, so the two never meet.
  public init(server id: RemoteId) { self.init(high: Int64(bitPattern: id.high), low: Int64(bitPattern: id.low)) }

  /// Made by `init(server:)`: nothing of it is in the database.
  public var isServerOnly: Bool { high != 0 }
}

/// One photo or video. Two refs are equal when they are the same row, so a selection or a scroll anchor taken before an
/// upload still points at the photo after it.
public struct AssetRef: Sendable, Codable {
  public let row: RowKey
  public let remote: RemoteId?
  public let device: DeviceKey?

  /// Nil when it is nowhere: an asset is on the server, on the device, or both.
  public init?(row: RowKey, remote: RemoteId? = nil, device: DeviceKey? = nil) {
    guard remote != nil || device != nil else { return nil }
    self.row = row
    self.remote = remote
    self.device = device
  }

  public var isMerged: Bool { remote != nil && device != nil }

  /// The same row once the server knows it. Nil when it already is another server asset: a row never changes that.
  public func uploaded(as id: RemoteId) -> AssetRef? {
    guard remote == nil || remote == id else { return nil }
    return AssetRef(row: row, remote: id, device: device)
  }

  private enum Keys: String, CodingKey { case row, remote, device }

  public init(from decoder: any Decoder) throws {
    let box = try decoder.container(keyedBy: Keys.self)
    let remote = try box.decodeIfPresent(RemoteId.self, forKey: .remote)
    let device = try box.decodeIfPresent(DeviceKey.self, forKey: .device)
    guard let ref = AssetRef(row: try box.decode(RowKey.self, forKey: .row), remote: remote, device: device) else {
      throw DecodingError.dataCorruptedError(forKey: .row, in: box, debugDescription: "an asset that is nowhere")
    }
    self = ref
  }

  public func encode(to encoder: any Encoder) throws {
    var box = encoder.container(keyedBy: Keys.self)
    try box.encode(row, forKey: .row)
    try box.encodeIfPresent(remote, forKey: .remote)
    try box.encodeIfPresent(device, forKey: .device)
  }
}

extension AssetRef: Hashable {
  public static func == (a: AssetRef, b: AssetRef) -> Bool { a.row == b.row }
  public func hash(into hasher: inout Hasher) { hasher.combine(row) }
}
