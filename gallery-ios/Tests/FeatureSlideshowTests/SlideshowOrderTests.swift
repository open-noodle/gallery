import CoreAPI
import CoreModel
import Testing
@testable import FeatureSlideshow

/// The "delegate API" group of Flutter's `slideshow_page_test.dart`: which slide follows.
struct SlideshowOrderTests {
  private func settings(_ direction: SlideshowDirection = .forward, repeats: Bool = true) -> SlideshowSettings {
    var s = SlideshowSettings()
    s.direction = direction
    s.repeats = repeats
    return s
  }

  @Test func wrapsPastTheEnd() {
    #expect(SlideshowOrder.next(after: 0, count: 3, settings()) == 1)
    #expect(SlideshowOrder.next(after: 2, count: 3, settings()) == 0)
  }

  @Test func wrapsPastTheStartBackwards() {
    #expect(SlideshowOrder.next(after: 2, count: 3, settings(.backward)) == 1)
    #expect(SlideshowOrder.next(after: 0, count: 3, settings(.backward)) == 2)
  }

  @Test func endsAtTheLastSlideWithoutRepeat() {
    #expect(SlideshowOrder.next(after: 1, count: 3, settings(repeats: false)) == 2)
    #expect(SlideshowOrder.next(after: 2, count: 3, settings(repeats: false)) == nil)
  }

  @Test func endsAtTheFirstSlideBackwardsWithoutRepeat() {
    #expect(SlideshowOrder.next(after: 1, count: 3, settings(.backward, repeats: false)) == 0)
    #expect(SlideshowOrder.next(after: 0, count: 3, settings(.backward, repeats: false)) == nil)
  }

  @Test func endsWhenThereIsNothingToShow() {
    for direction in SlideshowDirection.allCases {
      #expect(SlideshowOrder.next(after: 0, count: 0, settings(direction)) == nil)
    }
  }

  /// Flutter's shuffle may draw the photo on screen again; here another one comes, while there is one.
  @Test func shuffleDrawsAnotherPhotoEveryTime() {
    for current in 0..<5 {
      for drawn in 0..<4 {
        let next = SlideshowOrder.next(after: current, count: 5, settings(.shuffle)) { n in
          #expect(n == 4)
          return drawn
        }
        #expect(next != current && next.map { (0..<5).contains($0) } == true)
      }
    }
    let all = Set((0..<4).compactMap { d in SlideshowOrder.next(after: 2, count: 5, settings(.shuffle)) { _ in d } })
    #expect(all == [0, 1, 3, 4])
    #expect(SlideshowOrder.next(after: 0, count: 1, settings(.shuffle)) == 0)
    #expect(SlideshowOrder.next(after: 0, count: 1, settings(.shuffle, repeats: false)) == nil)
  }

  @Test func aListIsWhatItWasGivenAndNothingOutsideIt() {
    let keys = (1...3).map { RowKey(low: Int64($0)) }
    let list = SlideshowList(keys)
    #expect(list.count == 3 && list.key(0) == keys[0] && list.key(2) == keys[2])
    #expect(list.key(-1) == nil && list.key(3) == nil)
    #expect(SlideshowList([]).key(0) == nil)
  }
}
