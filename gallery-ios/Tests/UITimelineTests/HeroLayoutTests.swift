import CoreGraphics
import Testing
@testable import UITimeline

/// The words on a page's cover never stand under the navigation bar's buttons: the cover grows for them at large text, and
/// they are hidden above the bar as the page scrolls.
struct HeroLayoutTests {
  /// Given words that fit, then the cover keeps its height; given the words of an accessibility text size, which reached up
  /// behind the buttons of a 106-point bar, then it grows until they stand below the bar and its fade, up to the most it may.
  @Test func theCoverGrowsForItsWordsAndNoMore() {
    #expect(HeroLayout.height(base: 320, words: 130, bar: 106, most: 600) == 320)
    let large = HeroLayout.height(base: 320, words: 260, bar: 106, most: 600)
    #expect(large - HeroLayout.inset - 260 >= 106 + HeroLayout.fade, "the words' top is below the bar and its fade")
    #expect(HeroLayout.height(base: 320, words: 900, bar: 106, most: 600) == 600)
  }

  /// Given the page scrolled up, then the line above which nothing of the words shows moves down the cover with the bar's
  /// edge; pulled down, it stays at the bar.
  @Test func theWordsAreCutAtTheBar() {
    #expect(HeroLayout.cut(bar: 106, scrolled: 0) == 106)
    #expect(HeroLayout.cut(bar: 106, scrolled: 150) == 256)
    #expect(HeroLayout.cut(bar: 106, scrolled: -40) == 106)
  }
}
