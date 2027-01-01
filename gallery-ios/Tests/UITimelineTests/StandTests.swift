import CoreModel
import Testing
@testable import UITimeline

/// Where another list of a page's photos opens: at the photo the user is at, or the closest in time.
struct StandTests {
  /// Keys and days from the top of the list down.
  private func index(_ rows: [(key: Int64, day: Int32)]) -> TimelineIndex { Make.index(rows.map(\.key), rows.map(\.day)) }

  /// Three photos on day 90, five on day 60 and two on day 10; the user is at the third of day 60.
  private var page: TimelineIndex {
    index([(1, 90), (2, 90), (3, 90), (4, 60), (5, 60), (6, 60), (7, 60), (8, 60), (9, 10), (10, 10)])
  }
  private var stand: Stand { Stand(page, GridPlace(key: RowKey(low: 6), y: 120))! }

  private func key(_ rows: [(key: Int64, day: Int32)]) -> Int64? {
    let to = index(rows)
    return stand.position(in: to).map { to.key($0).low }
  }

  @Test func thePhotoItselfOrTheClosestOfItsDay() {
    #expect(stand.day == 60)
    #expect(key([(1, 90), (6, 60), (9, 10)]) == 6)
    #expect(key([(1, 90), (4, 60), (7, 60), (9, 10)]) == 7)
    #expect(key([(1, 90), (4, 60), (8, 60), (9, 10)]) == 8, "two away on both sides: the one after")
    #expect(key([(1, 90), (77, 60), (9, 10)]) == 77, "one the page did not have")
  }

  /// Newest first: a newer day ends, an older one begins, nearest to the user. Oldest first: the other way round.
  @Test func theClosestDayInEitherOrder() {
    #expect(key([(1, 90), (3, 90), (9, 10), (10, 10)]) == 3)
    #expect(key([(1, 120), (9, 10), (10, 10)]) == 9)
    #expect(key([(10, 10), (9, 10), (1, 200)]) == 9)
    #expect(key([(10, 10), (3, 90), (1, 90)]) == 3)
    #expect(key([(9, 10)]) == 9)
    #expect(key([]) == nil)
  }

  @Test func itIsLeftWhenTheUserScrolls() {
    #expect(stand.isAt(stand))
    #expect(!stand.isAt(Stand(page, GridPlace(key: RowKey(low: 6), y: 90))))
    #expect(!stand.isAt(Stand(page, GridPlace(key: RowKey(low: 5), y: 120))) && !stand.isAt(nil))
    #expect(Stand(page, GridPlace(key: RowKey(low: 99), y: 0)) == nil)
  }
}
