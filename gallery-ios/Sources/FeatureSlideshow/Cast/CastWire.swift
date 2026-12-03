import Foundation

/// One message of the Cast protocol (CASTV2): who to whom, in which namespace, and its JSON as text. Binary payloads are
/// for device authentication, which this app does not ask for (as the Flutter app's `cast` package).
public struct CastEnvelope: Hashable, Sendable {
  public var source: String
  public var destination: String
  public var namespace: String
  public var payload: String

  public init(_ source: String, _ destination: String, _ namespace: String, _ payload: String) {
    self.source = source
    self.destination = destination
    self.namespace = namespace
    self.payload = payload
  }
}

/// The frame of CASTV2: four bytes of length, big-endian, then a `CastMessage` in protocol buffers, written by hand: seven
/// fields are not worth a library (spec 4.8).
public enum CastWire {
  /// Receivers send status of a few kilobytes; more than this is not a receiver, and is not read into memory.
  public static let largest = 64 * 1024

  public static func frame(_ e: CastEnvelope) -> Data {
    var m = Data()
    m.append(0x08); m.append(0x00)  // protocol_version: CASTV2_1_0
    text(2, e.source, into: &m)
    text(3, e.destination, into: &m)
    text(4, e.namespace, into: &m)
    m.append(0x28); m.append(0x00)  // payload_type: STRING
    text(6, e.payload, into: &m)
    var out = Data()
    let n = UInt32(m.count)
    out.append(contentsOf: [UInt8(n >> 24 & 255), UInt8(n >> 16 & 255), UInt8(n >> 8 & 255), UInt8(n & 255)])
    return out + m
  }

  /// The length a frame's four bytes announce. Nil when it is larger than any receiver sends.
  public static func length(_ head: Data) -> Int? {
    guard head.count == 4 else { return nil }
    let b = [UInt8](head)
    let n = Int(b[0]) << 24 | Int(b[1]) << 16 | Int(b[2]) << 8 | Int(b[3])
    return n <= largest ? n : nil
  }

  /// A message's body. Nil for one that cannot be read or carries no text; fields it does not know are passed over.
  public static func read(_ body: Data) -> CastEnvelope? {
    let b = [UInt8](body)
    var i = 0
    var fields: [Int: String] = [:]
    func varint() -> UInt64? {
      var value: UInt64 = 0, shift: UInt64 = 0
      while i < b.count, shift < 64 {
        let byte = b[i]
        i += 1
        value |= UInt64(byte & 0x7f) << shift
        if byte & 0x80 == 0 { return value }
        shift += 7
      }
      return nil
    }
    while i < b.count {
      guard let tag = varint() else { return nil }
      let field = Int(tag >> 3)
      switch tag & 7 {
      case 0: guard varint() != nil else { return nil }
      case 1: i += 8
      case 5: i += 4
      case 2:
        guard let n = varint(), n <= UInt64(b.count - i) else { return nil }
        let end = i + Int(n)
        if [2, 3, 4, 6].contains(field) { fields[field] = String(decoding: b[i..<end], as: UTF8.self) }
        i = end
      default: return nil
      }
      if i > b.count { return nil }
    }
    guard let source = fields[2], let destination = fields[3], let namespace = fields[4], let payload = fields[6] else { return nil }
    return CastEnvelope(source, destination, namespace, payload)
  }

  private static func text(_ field: UInt8, _ value: String, into m: inout Data) {
    let bytes = Array(value.utf8)
    m.append(field << 3 | 2)
    var n = UInt64(bytes.count)
    repeat {
      var byte = UInt8(n & 0x7f)
      n >>= 7
      if n > 0 { byte |= 0x80 }
      m.append(byte)
    } while n > 0
    m.append(contentsOf: bytes)
  }
}
