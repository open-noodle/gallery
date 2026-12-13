import Foundation
import Testing
@testable import CoreModel

struct SafeJSONTests {
  private func parse(_ text: String) -> Any? { parsedJSON(Data(text.utf8)) }

  /// Without the check, the parser follows the depth until the stack ends and the app with it.
  @Test(arguments: ["[", "{\"a\":", "[[{\"b\":["]) func whatIsTooDeepIsNoJSON(_ shape: String) {
    #expect(parse(String(repeating: shape, count: 200_000)) == nil)
    _ = MemoryFacts(json: Data(String(repeating: shape, count: 200_000).utf8))
  }

  @Test func depthIsCountedOutsideTextOnly() {
    #expect(parse("[\"" + String(repeating: "[{", count: 500) + "\"]") != nil)
    #expect(parse("[\"\\\"" + String(repeating: "[", count: 500) + "\"]") != nil)
    #expect(parse(String(repeating: "[", count: 64) + String(repeating: "]", count: 64)) != nil)
    #expect(parse(String(repeating: "[", count: 65) + String(repeating: "]", count: 65)) == nil)
    #expect(parse("[" + Array(repeating: "[]", count: 500).joined(separator: ",") + "]") != nil)
  }
}
