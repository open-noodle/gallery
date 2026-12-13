import CoreHTTP
import CoreModel
import Foundation

/// The server's types, generated (tools/openapi.mjs).
public enum DTO {}

/// A JSON field that may be left out or null, which mean different things ("leave it" and "clear it" in an update).
public enum Field<Value: Sendable & Hashable>: Hashable, Sendable {
  /// Not in the JSON at all. Never written.
  case absent
  case null
  case value(Value)

  public var valueOrNil: Value? { if case let .value(v) = self { v } else { nil } }
}

extension Field: Decodable where Value: Decodable {
  public init(from decoder: any Decoder) throws {
    let box = try decoder.singleValueContainer()
    self = box.decodeNil() ? .null : .value(try box.decode(Value.self))
  }
}

extension Field: Encodable where Value: Encodable {
  public func encode(to encoder: any Encoder) throws {
    var box = encoder.singleValueContainer()
    if case let .value(v) = self { try box.encode(v) } else { try box.encodeNil() }
  }
}

// Synthesized Codable picks these over the general ones, so an absent field stays absent both ways.
extension KeyedDecodingContainer {
  func decode<V: Decodable & Sendable & Hashable>(_: Field<V>.Type, forKey key: Key) throws -> Field<V> {
    guard contains(key) else { return .absent }
    return try decodeNil(forKey: key) ? .null : .value(try decode(V.self, forKey: key))
  }
}

extension KeyedEncodingContainer {
  mutating func encode<V: Encodable & Sendable & Hashable>(_ field: Field<V>, forKey key: Key) throws {
    switch field {
    case .absent: break
    case .null: try encodeNil(forKey: key)
    case let .value(v): try encode(v, forKey: key)
    }
  }
}

/// JSON of no fixed shape, kept as it came.
public enum JSONValue: Hashable, Sendable, Codable {
  case null
  case bool(Bool)
  case int(Int)
  case double(Double)
  case string(String)
  case array([JSONValue])
  case object([String: JSONValue])

  public init(from decoder: any Decoder) throws {
    let box = try decoder.singleValueContainer()
    if box.decodeNil() { self = .null }
    else if let v = try? box.decode(Bool.self) { self = .bool(v) }
    else if let v = try? box.decode(Int.self) { self = .int(v) }
    else if let v = try? box.decode(Double.self) { self = .double(v) }
    else if let v = try? box.decode(String.self) { self = .string(v) }
    else if let v = try? box.decode([JSONValue].self) { self = .array(v) }
    else { self = .object(try box.decode([String: JSONValue].self)) }
  }

  public func encode(to encoder: any Encoder) throws {
    var box = encoder.singleValueContainer()
    switch self {
    case .null: try box.encodeNil()
    case let .bool(v): try box.encode(v)
    case let .int(v): try box.encode(v)
    case let .double(v): try box.encode(v)
    case let .string(v): try box.encode(v)
    case let .array(v): try box.encode(v)
    case let .object(v): try box.encode(v)
    }
  }
}

/// What the generated calls run on.
public struct ApiCaller: Sendable {
  let transport: any HTTPTransport
  public init(_ transport: any HTTPTransport) { self.transport = transport }

  func encode(_ body: some Encodable) throws -> Data {
    let encoder = JSONEncoder()
    encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
    return try encoder.encode(body)
  }

  func send(_ request: ApiRequest) async throws { _ = try await transport.execute(request) }

  func fetch<T: Decodable>(_ request: ApiRequest) async throws -> T {
    let data = try await transport.execute(request)
    guard isShallowJSON(data) else { throw AppError.bug(UndecodableAnswer()) }
    do {
      return try JSONDecoder().decode(T.self, from: data)
    } catch let error as DecodingError {
      throw AppError.bug(UndecodableAnswer(error))
    }
  }
}

/// The error's own text quotes the answer, which may hold anything, so only its kind is kept.
struct UndecodableAnswer: Error, CustomStringConvertible {
  let description: String
  init() { description = "undecodable answer: too deep" }

  init(_ error: DecodingError) {
    description = switch error {
    case .typeMismatch: "undecodable answer: type mismatch"
    case .valueNotFound: "undecodable answer: value missing"
    case .keyNotFound: "undecodable answer: field missing"
    case .dataCorrupted: "undecodable answer: no JSON"
    @unknown default: "undecodable answer"
    }
  }
}

func queryText(_ value: some Any) -> String {
  if let raw = value as? any RawRepresentable { return "\(raw.rawValue)" }
  return "\(value)"
}

func queryValue(_ value: Any?) -> [String] {
  guard let value else { return [] }
  if let list = value as? [Any] { return list.map { queryText($0) } }
  return [queryText(value)]
}
