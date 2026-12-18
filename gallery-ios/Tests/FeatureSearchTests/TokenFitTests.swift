import Foundation
import Testing
@testable import FeatureSearch

/// The field's tokens stay on one line at any width (issue 1420): the longest gives way first, down to its symbol alone.
struct TokenFitTests {
  /// A token: 30 for its symbol and padding, 8 a letter, 4 between two tokens.
  private func width(_ texts: [String]) -> CGFloat {
    CGFloat(texts.reduce(0) { $0 + 30 + 8 * $1.count } + 4 * max(0, texts.count - 1))
  }

  private func width(_ tokens: [(Int, String)]) -> CGFloat { width(tokens.map(\.1)) }

  @Test func tokensThatFitAreLeftAlone() {
    let texts = ["Photos", "Similar to this photo"]
    #expect(TokenFit.fit(texts, room: width(texts), width: width) == texts)
  }

  @Test func theLongestGivesWayAndTheRowFits() {
    let texts = ["Photos", "Similar to this photo"]
    let room = width(texts) - 60
    let shown = TokenFit.fit(texts, room: room, width: width)
    #expect(shown[0] == "Photos", "the short one keeps its word")
    #expect(shown[1].hasSuffix("…") && shown[1].hasPrefix("Similar"))
    #expect(width(shown) <= room)
    #expect(width(shown) > room - 5 * 8, "no more than a word's end goes beyond what is needed")
    #expect(!shown[1].hasSuffix(" …") && !shown[1].dropLast().hasSuffix(" "))
  }

  @Test func whenOneIsDownToItsSymbolTheNextGives() {
    let texts = ["Anna", "Kyoto in the spring", "Photos"]
    let room = width(["", "", "Pho…"])
    let shown = TokenFit.fit(texts, room: room, width: width)
    #expect(width(shown) <= room)
    #expect(shown[1] == "", "the longest is its symbol alone")
  }

  @Test func tooNarrowForSymbolsShowsThemAllTheSame() {
    let shown = TokenFit.fit(["Anna", "Kyoto"], room: 10, width: width)
    #expect(shown == ["", ""])
  }

  @Test func aWordCutShortGoesWhole() {
    let texts = ["Similar to this photo"]
    // Room for "Similar t…": "Similar…" instead.
    let shown = TokenFit.fit(texts, room: width(["Similar t…"]), width: width)
    #expect(shown == ["Similar…"])
  }

  @Test func aCutNeverSplitsALetterOrEndsOnASpace() {
    #expect(TokenFit.cut("Similar to", 8) == "Similar…")
    #expect(TokenFit.cut("👨‍👩‍👧 family", 1) == "👨‍👩‍👧…")
    #expect(TokenFit.cut("Kyoto", 9) == "Kyoto")
    #expect(TokenFit.cut("Kyoto", 0) == "")
  }
}
