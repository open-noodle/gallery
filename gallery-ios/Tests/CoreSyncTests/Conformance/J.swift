import CoreModel
import CryptoKit
import Foundation

/// JSON in a test. Numbers are compared by value.
enum J: Hashable, Sendable {
  case null
  case bool(Bool)
  case number(Double)
  case text(String)
  case list([J])
  case object([String: J])

  init(_ text: String) { self = .text(text) }
  init(_ number: Int) { self = .number(Double(number)) }
  init(_ texts: [String]) { self = .list(texts.map { .text($0) }) }

  init(any value: Any?) {
    switch value {
    case let text as String: self = .text(text)
    case let number as NSNumber:
      self = CFGetTypeID(number) == CFBooleanGetTypeID() ? .bool(number.boolValue) : .number(number.doubleValue)
    case let list as [Any]: self = .list(list.map { J(any: $0) })
    case let object as [String: Any]: self = .object(object.mapValues { J(any: $0) })
    default: self = .null
    }
  }

  init(parsing data: Data) throws {
    self.init(any: try JSONSerialization.jsonObject(with: data, options: .fragmentsAllowed))
  }

  init(parsing text: String) throws { try self.init(parsing: Data(text.utf8)) }

  var any: Any {
    switch self {
    case .null: NSNull()
    case let .bool(value): value
    case let .number(value): Int(exactly: value).map { $0 as Any } ?? value
    case let .text(value): value
    case let .list(values): values.map(\.any)
    case let .object(values): values.mapValues(\.any)
    }
  }

  var json: String {
    let data = try? JSONSerialization.data(withJSONObject: any, options: [.fragmentsAllowed, .sortedKeys, .withoutEscapingSlashes])
    return String(decoding: data ?? Data(), as: UTF8.self)
  }

  subscript(name: String) -> J? {
    get { if case let .object(values) = self { values[name] } else { nil } }
    set {
      guard case var .object(values) = self else { return }
      values[name] = newValue
      self = .object(values)
    }
  }

  var fields: [String: J] { if case let .object(values) = self { values } else { [:] } }
  var items: [J] { if case let .list(values) = self { values } else { [] } }
  var string: String? { if case let .text(value) = self { value } else { nil } }
  var double: Double? { if case let .number(value) = self { value } else { nil } }
  var isNull: Bool { self == .null }

  /// As one would write the value into a sentence.
  var plain: String { string ?? json }

  func with(_ other: J) -> J { .object(fields.merging(other.fields) { $1 }) }

  func without(_ name: String) -> J {
    var copy = fields
    copy[name] = nil
    return .object(copy)
  }
}

extension J: ExpressibleByNilLiteral, ExpressibleByBooleanLiteral, ExpressibleByIntegerLiteral, ExpressibleByFloatLiteral,
  ExpressibleByStringInterpolation, ExpressibleByArrayLiteral, ExpressibleByDictionaryLiteral {
  init(nilLiteral: ()) { self = .null }
  init(booleanLiteral value: Bool) { self = .bool(value) }
  init(integerLiteral value: Int) { self = .number(Double(value)) }
  init(floatLiteral value: Double) { self = .number(value) }
  init(stringLiteral value: String) { self = .text(value) }
  init(arrayLiteral values: J...) { self = .list(values) }
  init(dictionaryLiteral values: (String, J)...) { self = .object(Dictionary(values) { $1 }) }
}

extension J: CustomStringConvertible {
  var description: String { json }
}

/// A name's id, always the same.
func uuid(_ name: String) -> String {
  let b = Array(Insecure.MD5.hash(data: Data(name.utf8)))
  return UUID(uuid: (b[0], b[1], b[2], b[3], b[4], b[5], b[6], b[7], b[8], b[9], b[10], b[11], b[12], b[13], b[14], b[15]))
    .uuidString.lowercased()
}

func id(_ name: String) -> J { .text(uuid(name)) }

func remoteId(_ name: String) -> RemoteId { RemoteId(uuid(name)) ?? RemoteId(high: 0, low: 0) }

/// A line of a stream.
func line(_ type: String, _ data: J, _ ack: String) -> String { J.object(["type": .text(type), "data": data, "ack": .text(ack)]).json + "\n" }
