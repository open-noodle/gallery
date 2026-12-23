import CoreGraphics
import CoreModel
import Foundation
import Testing
@testable import HomeWidgets

/// On this day (`specs/2026-12-15-native-widgets-design.md`, "2. On this day"): today's memories in the server's order, led by
/// how long ago they were; the medium and large sizes list each memory; without any, random photos of all.
struct OnThisDayTests {
  private let start: Int64 = 1_800_000_000_000
  private var now: Date { Date(timeIntervalSince1970: Double(start) / 1000) }
  private var state: WidgetState { WidgetState(seed: 7, start: start) }
  private let pixels = CGSize(width: 510, height: 510)

  private func memory(_ n: Int, _ title: String, years: Int?) -> ShelfMemory {
    ShelfMemory(
      id: id(100 + n), title: title, yearsAgo: years, count: 10 * n, yearsAgoText: years.map { "\($0) years ago" }, countText: "\(10 * n) photos"
    )
  }

  private func photo(_ n: Int, of memory: ShelfMemory, takenAt: String) -> ShelfPhoto {
    ShelfPhoto(id: id(n), file: "\(n).jpg", caption: memory.title, link: .memory(memory.id), takenAt: takenAt, memory: memory)
  }

  /// Five memories, as the writer puts them: the first photo of each first, in the server's order, then the next of each.
  private var shelf: Shelf {
    let snow = memory(1, "Snow day", years: 3), city = memory(2, "Vienna markets", years: 5), mia = memory(3, "Mia's first winter", years: 7)
    let lake = memory(4, "Lake", years: 10), trip = memory(5, "Recent trip", years: nil)
    var shelf = Shelf(writtenAt: 1)
    shelf[.all] = ShelfSet((1...20).map { ShelfPhoto(id: id($0), file: "\($0).jpg", link: .photo(id($0))) })
    shelf[.memories] = ShelfSet([
      photo(60, of: snow, takenAt: "2023-12-15"), photo(61, of: city, takenAt: "2021-12-15"), photo(62, of: mia, takenAt: "2019-12-15"),
      photo(63, of: lake, takenAt: "2016-12-15"), photo(64, of: trip, takenAt: "2026-11-02"), photo(65, of: snow, takenAt: "2023-12-15"),
    ])
    return shelf
  }

  private func plan(_ size: HomeWidgetSize, _ shelf: Shelf? = nil) -> WidgetTimelinePlan {
    WidgetPlanner.onThisDay(shelf: .ready(shelf ?? self.shelf), size: size, pixels: pixels, now: now, state: state)
  }

  /// Small: the first memory's photo, how long ago it was, its title and date; a tap opens it. Put forward on such a day.
  @Test func smallLeadsWithTheFirstMemory() {
    let plan = plan(.small)
    let first = plan.entries[0]
    #expect(first.photo?.id == id(60) && first.photo?.memory?.yearsAgoText == "3 years ago" && first.caption == "Snow day")
    #expect(first.captionDate == "2023-12-15" && first.photo?.link.path == "memory?id=\(id(101))")
    #expect(first.rows.isEmpty && first.badge == nil && !first.controls && first.relevance == 1)
    // In the server's order, then round again, twenty minutes apart.
    #expect(plan.entries.map(\.photo?.id) == [60, 61, 62, 63, 64, 65].map(id) && plan.reload == .atEnd)
    #expect(plan.entries[1].date == now.addingTimeInterval(20 * 60))
  }

  /// Medium: the photo with an "On this day" badge, and today's memories beside it, three at most, each by its first photo.
  @Test func mediumListsThreeMemoriesInTheirOrder() {
    let entry = plan(.medium).entries[0]
    #expect(entry.badge == WidgetBadge(kind: .memories))
    #expect(entry.rows.map(\.id) == [id(60), id(61), id(62)])
    #expect(entry.rows.map(\.link.path) == [101, 102, 103].map { "memory?id=\(id($0))" })
    // The list does not move with the photo.
    #expect(plan(.medium).entries[3].rows.map(\.id) == [id(60), id(61), id(62)])
  }

  /// Large: the hero photo with its years and title, and a strip of up to four memories.
  @Test func largeHasAStripOfFour() {
    let entry = plan(.large).entries[0]
    #expect(entry.rows.map(\.id) == [id(60), id(61), id(62), id(63)] && entry.badge == nil && !entry.controls)
    #expect(entry.photo?.memory?.countText == "10 photos")
  }

  /// Without memories today, random photos of all without any years, as the frame draws all photos at its smallest.
  @Test(arguments: HomeWidgetSize.allCases)
  func withoutMemoriesItIsAPhotoFrameOfAll(_ size: HomeWidgetSize) {
    var empty = shelf
    empty[.memories] = ShelfSet([])
    let plan = plan(size, empty)
    let frame = WidgetPlanner.frame(.all, caption: .off, size: .small, shelf: .ready(empty), pixels: pixels, now: now, state: state)
    #expect(plan == frame)
    #expect(plan.entries.allSatisfy { $0.photo?.memory == nil && $0.rows.isEmpty && $0.relevance == nil && $0.caption == nil })
  }

  /// The writer keeps every memory on the shelf: the first photo of each before the second of any.
  @Test func theWriterTakesTheFirstPhotoOfEachMemoryFirst() {
    let memories = [["a1", "a2", "a3"], ["b1"], ["c1", "c2"]]
    #expect(ShelfMemories.interleaved(memories, count: 5) == ["a1", "b1", "c1", "a2", "c2"])
    #expect(ShelfMemories.interleaved(memories, count: 2) == ["a1", "b1"])
    #expect(ShelfMemories.interleaved([[String]](), count: 5).isEmpty)
  }

  /// The lane is fetched again at the first background run after local midnight: the day it was fetched is not today.
  @Test func theLaneIsStaleOnceTheDayTurns() throws {
    let zone = try #require(TimeZone(identifier: "Europe/Berlin"))
    // 2027-01-15 23:30 in Berlin, then 00:30 the next day.
    let before = Date(timeIntervalSince1970: 1_800_052_200), after = before.addingTimeInterval(3600)
    let day = ShelfMemories.day(before, in: zone)
    #expect(!ShelfMemories.isStale(fetchedOn: day, now: before, in: zone))
    #expect(ShelfMemories.isStale(fetchedOn: day, now: after, in: zone))
    #expect(ShelfMemories.isStale(fetchedOn: nil, now: before, in: zone))
    // The same instant is still the day before in New York.
    #expect(!ShelfMemories.isStale(fetchedOn: ShelfMemories.day(before, in: TimeZone(identifier: "America/New_York")!), now: after,
                                  in: TimeZone(identifier: "America/New_York")!))
  }
}
