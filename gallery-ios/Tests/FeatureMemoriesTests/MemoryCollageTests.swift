import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Testing
@testable import FeatureMemories

/// The cases the web and Android run too: gallery-android/fixtures/memory_collage.
@MainActor
struct MemoryCollageTests {
  struct Case: CustomTestStringConvertible, @unchecked Sendable {
    let id: String
    let steps: [[String: Any]]
    var testDescription: String { id }
  }

  nonisolated static let cases: [Case] = {
    var repo = URL(fileURLWithPath: #filePath)
    for _ in 0..<4 { repo.deleteLastPathComponent() }
    let data = try! Data(contentsOf: repo.appendingPathComponent("gallery-android/fixtures/memory_collage/memory_collage.json"))
    let json = try! JSONSerialization.jsonObject(with: data) as! [String: Any]
    return (json["cases"] as! [[String: Any]]).map { Case(id: $0["id"] as! String, steps: $0["steps"] as! [[String: Any]]) }
  }()

  @Test(arguments: cases) func isTheSameEverywhere(_ one: Case) {
    for step in one.steps {
      let input = step["input"] as! [String: Any], shape = (input["shape"] as! NSNumber).doubleValue
      let photos = (input["photos"] as! [[String: Any]]).map {
        CollagePhoto(width: $0["width"] as? Int, height: $0["height"] as? Int, isVideo: $0["isVideo"] as! Bool, at: ($0["at"] as! NSNumber).int64Value)
      }
      let wanted = step["expected"] as! [[String: NSNumber]]
      switch step["fn"] as! String {
      case "pages":
        #expect(CollagePage.pages(photos, shape: shape) == wanted.map { CollagePage(start: $0["start"]!.intValue, count: $0["count"]!.intValue) })
      case "places":
        let places = CollagePlace.places(photos, shape: shape)
        #expect(places.count == wanted.count)
        for (place, wanted) in zip(places, wanted) {
          let found = ["x": place.x, "y": place.y, "width": place.width, "height": place.height]
          for (key, value) in wanted { #expect(abs(found[key]! - value.doubleValue) < 0.001, "\(key)") }
        }
      case let other: Issue.record("nothing runs \(other)")
      }
    }
  }

  /// Seven landscape photos, an hour apart: on a phone the fourth to the sixth share a slide.
  private func play(photo: Int = 0, isCollage: Bool = true) -> MemoryPlay {
    let photos = (1...7).map { FeatureMemoriesTests.photo(Int64($0), width: 4000, height: 3000, at: Int64($0) * 3_600_000) }
    let play = MemoryPlay([memory(1, photos: photos), memory(2)], at: 0, photo: photo, isCollage: isCollage)
    play.shape = 0.46
    play.isReady = true
    return play
  }

  @Test func aCollageIsOneStepEitherWay() {
    let play = play()
    #expect(play.slides(of: 0).map(\.count) == [1, 1, 1, 3, 1])
    #expect([play.next(), play.next(), play.next()] == [.photo(1), .photo(2), .photo(3)])
    #expect(play.seen.count == 3 && play.index == 3 && play.slide.isShared)
    #expect(play.ahead(2).map { $0.facts.ref.row.low } == [7, 20], "what is beyond the slide")
    #expect(play.next() == .photo(6) && play.previous() == .photo(3) && play.previous() == .photo(2))
  }

  @Test func whatWasSeenStaysWhenTheScreenTurns() {
    let play = play(photo: 5)
    #expect(play.photo == 3 && play.seen.count == 3, "its slide, from its first photo")
    play.shape = 1.4
    #expect(play.photo == 3 && play.seen.count == 1)
  }

  @Test func turnedOffTheyComeOneAtATime() {
    #expect(play(isCollage: false).slides(of: 0).map(\.count) == Array(repeating: 1, count: 7))
  }

  @Test func theDaysOfACollageAreSaidOnce() {
    let play = MemoryPlay(
      [memory(1, photos: (1...6).map { photo(Int64($0), CalendarDay(year: 2020, month: 5, day: 3 + $0), width: 4000, height: 3000) })], at: 0, photo: 3, isCollage: true)
    play.shape = 0.46
    let words = MemoryWords(StringCatalog.shared.strings(.english))
    #expect(words.dates(play.seen).contains("7") && words.dates(play.seen).contains("9, 2020"))
    #expect(words.dates([play.seen[0]]) == "May 7, 2020" && words.dates([]).isEmpty)
  }

  @Test func theClosingPageHasNoSlide() {
    let play = play()
    play.turn(to: 2)
    #expect(play.seen.isEmpty && play.slide.count == 0)
    play.shape = 1
    #expect(play.hasEnded)
  }
}
