import CoreModel
import Foundation
import Testing

/// JSON that the check of its depth reads one way and the parser another way.
struct Attack2JSONTests {
  /// The parser takes UTF-16 and UTF-32 as well, where a byte of a letter may look like a quote.
  @Test(arguments: [String.Encoding.utf16LittleEndian, .utf16BigEndian, .utf16, .utf32LittleEndian, .utf32BigEndian, .utf32])
  func noEncodingHidesADepthFromTheCheck(_ encoding: String.Encoding) throws {
    // One byte of U+2200 is a quote's.
    let text = "[\"\u{2200}\"," + String(repeating: "[", count: 400) + String(repeating: "]", count: 401)
    #expect(parsedJSON(try #require(text.data(using: encoding))) == nil)
  }

  @Test func textOfAnyKindIsStillRead() {
    for text in [#"{"a":"\u0000"}"#, "{\"a\":\"\u{2200}\u{1F642}\"}", "\u{FEFF}{\"a\":\"b\"}", #"{"a":"[[["}"#] {
      #expect((parsedJSON(Data(text.utf8)) as? [String: Any])?["a"] is String, "\(text)")
    }
  }
}
