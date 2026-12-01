import Foundation

/// Nil for what is no JSON, and for JSON of a depth no server of ours has: `JSONSerialization` follows it until the stack ends.
public func parsedJSON(_ data: Data) -> Any? {
  var depth = 0, inText = false, escaped = false
  for byte in data {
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
    if depth > 64 { return nil }
  }
  return try? JSONSerialization.jsonObject(with: data)
}
