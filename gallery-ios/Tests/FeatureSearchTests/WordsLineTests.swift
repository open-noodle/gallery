#if os(macOS)
  import AppKit
#endif
import SwiftUI
import Testing
@testable import FeatureSearch

/// A name in the search's lists breaks between its words, never inside one.
struct WordsLineTests {
  @Test func aLineMayBreakAfterASpaceAndAHyphen() {
    #expect(WordsLine<EmptyView>.words("Bosnia and Herzegovina") == ["Bosnia", "and", "Herzegovina"])
    #expect(WordsLine<EmptyView>.words("Bosznia-Hercegovina") == ["Bosznia-", "Hercegovina"])
    #expect(WordsLine<EmptyView>.words("德國") == ["德", "國"])
    #expect(WordsLine<EmptyView>.words("") == [])
  }

  #if os(macOS)
    /// The height of a view as wide as `width`, and the widths of its parts in the same font.
    @MainActor private func height(_ view: some View, _ width: CGFloat) -> CGFloat {
      NSHostingController(rootView: view.font(.system(size: 34))).sizeThatFits(in: CGSize(width: width, height: 1000)).height
    }

    @MainActor private func width(_ text: String) -> CGFloat {
      NSHostingController(rootView: Text(text).font(.system(size: 34))).sizeThatFits(in: CGSize(width: 1000, height: 1000)).width.rounded(.up)
    }

    @Test @MainActor func theCountGoesUnderTheNameOnlyWhereAWordWouldBreak() {
      let line = WordsLine(name: "Germany") { Text("1,204") }
      let one = height(Text("Germany"), 1000), fits = width("Germany") + 8 + width("1,204")
      #expect(height(line, fits + 1) == one, "beside it")
      #expect(height(line, fits - 2) == 2 * one, "under it: one line for the name, one for the count")
      // Beside the count a name this narrow would take a line for every letter or two.
      #expect(height(line, width("Germany") + 2) == 2 * one, "still two lines where only the name fits")
    }

    @Test @MainActor func aNameOfSeveralWordsTakesLinesBesideTheCount() {
      let line = WordsLine(name: "Bosnia and Herzegovina") { Text("1,204") }
      let one = height(Text("Germany"), 1000), two = height(Text("Bosnia and Herzegovina"), width("Herzegovina") + 2)
      #expect(two > one)
      #expect(height(line, width("Herzegovina") + 8 + width("1,204") + 2) == two, "as wide as its longest word")
    }

    @Test @MainActor func aButtonAfterTheCountGoesUnderBoth() {
      let row = BesideOrUnder(spacing: 12) {
        Button {} label: { WordsLine(name: "Germany") { Text("1,204") } }.buttonStyle(.plain)
        Text("Cities")
      }
      let one = height(Text("Germany"), 1000), line = width("Germany") + 8 + width("1,204")
      #expect(height(row, line + 12 + width("Cities") + 2) == one, "all on a line")
      #expect(height(row, line + 2) == 2 * one, "the button alone under it")
      #expect(height(row, line - 2) == 3 * one, "each on its own")
    }
  #endif
}
