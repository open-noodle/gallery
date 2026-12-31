import Foundation

/// Nil for what is no JSON, and for JSON of a depth no server of ours has: `JSONSerialization` follows it until the stack ends.
/// It reads UTF-16 and UTF-32 as well, where depth would be counted in other bytes; those always have a zero.
public func parsedJSON(_ data: Data) -> Any? { isShallowJSON(data) ? try? JSONSerialization.jsonObject(with: data) : nil }

extension NSNumber {
  /// A true or false of JSON. `as? Bool` takes a 1 or a 0 for one as well.
  public var isJSONFlag: Bool {
    #if canImport(Darwin)
      return CFGetTypeID(self) == CFBooleanGetTypeID()
    #else
      // Linux has no CFBoolean to ask. Of what its JSON gives, only the flags are of this type.
      return String(cString: objCType) == "c"
    #endif
  }
}

/// For what follows the depth of JSON itself, such as types that hold themselves.
public func isShallowJSON(_ data: Data) -> Bool {
  var depth = 0, inText = false, escaped = false
  for byte in data {
    if byte == 0 { return false }
    if inText {
      if escaped { escaped = false } else if byte == UInt8(ascii: "\\") { escaped = true } else if byte == UInt8(ascii: "\"") { inText = false }
      continue
    }
    switch byte {
    case UInt8(ascii: "\""): inText = true
    case UInt8(ascii: "["), UInt8(ascii: "{"): depth += 1
    case UInt8(ascii: "]"), UInt8(ascii: "}"): depth -= 1
    default: break
    }
    if depth > 64 { return false }
  }
  return true
}
