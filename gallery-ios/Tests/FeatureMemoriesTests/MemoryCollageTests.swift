import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import FeatureMemories
import UIMusic

/// The cases the web and Android run too: gallery-android/fixtures/memory_collage.
struct MemoryCollageTests {
  struct Case: CustomTestStringConvertible, @unchecked Sendable {
    let id: String
    let steps: [[String: Any]]
    var testDescription: String { id }
  }

  static let cases: [Case] = {
    var repo = URL(fileURLWithPath: #filePath)
    for _ in 0..<4 { repo.deleteLastPathComponent() }
    let data = try! Data(contentsOf: repo.appendingPathComponent("gallery-android/fixtures/memory_collage/memory_collage.json"))
    let json = try! JSONSerialization.jsonObject(with: data) as! [String: Any]
    return (json["cases"] as! [[String: Any]]).map { Case(id: $0["id"] as! String, steps: $0["steps"] as! [[String: Any]]) }
  }()

  private func photos(_ input: [String: Any]) -> [CollagePhoto] {
    (input["photos"] as! [[String: Any]]).map {
      CollagePhoto(width: $0["width"] as? Int, height: $0["height"] as? Int, isVideo: $0["isVideo"] as! Bool, at: ($0["at"] as! NSNumber).int64Value)
    }
  }

  private func look(_ value: Any?) -> MusicLook? { MusicLook((value as? String).flatMap { Data(base64Encoded: $0) }.map(Array.init)) }

  @Test(arguments: cases) func isTheSameEverywhere(_ one: Case) throws {
    for step in one.steps {
      let input = step["input"] as! [String: Any], expected = step["expected"]
      switch step["fn"] as! String {
      case "pages":
        let wanted = (expected as! [[String: Any]]).map {
          CollagePage(kind: .init(rawValue: $0["kind"] as! String)!, start: $0["start"] as! Int, count: $0["count"] as! Int)
        }
        #expect(CollagePage.pages(photos(input)) == wanted)
      case "places":
        let kind = CollagePage.Kind(rawValue: input["kind"] as! String)!
        let places = CollagePlace.places(kind, photos(input), shape: input["shape"] as! Double), wanted = expected as! [[String: Double]]
        #expect(places.count == wanted.count)
        for (place, wanted) in zip(places, wanted) {
          let found = ["x": place.x, "y": place.y, "width": place.width, "height": place.height, "turn": place.turn]
          for (key, value) in wanted { #expect(abs(found[key]! - value) < 0.001, "\(key)") }
        }
      case "stay":
        let photo = input["photo"] as! Int, page = try #require(CollagePage.pages(photos(input)).first { $0.photos.contains(photo) })
        #expect(page.stay(photo) == expected as? Double)
      case "music":
        let photos = (input["photos"] as! [[String: Any]]).map {
          MusicFacts.Photo(isVideo: $0["isVideo"] as! Bool, at: ($0["at"] as! NSNumber).int64Value, taken: (($0["taken"] ?? $0["at"]) as! NSNumber).int64Value,
            look: look($0["thumbhash"]))
        }
        let facts = MusicFacts(
          isBirthday: input["type"] as? String == "birthday", rule: input["rule"] as? String, theme: input["theme"] as? String,
          season: input["season"] as? String, region: input["region"] as? String, photos: photos,
          now: (input["now"] as! NSNumber).int64Value)
        #expect(facts.track == expected as? String)
        #expect(RecapTrack.all.contains { $0.id == facts.track })
      case "look":
        let look = look(input["thumbhash"]), wanted = expected as? [String: Double]
        #expect((look == nil) == (wanted == nil))
        if let look, let wanted { #expect(abs(look.light - wanted["light"]!) < 0.001 && abs(look.colour - wanted["colour"]!) < 0.001) }
      case let other: Issue.record("nothing runs \(other)")
      }
    }
  }

  @Test func theRulesReadWhatTheServerWrote() throws {
    let written = Data(#"{"ruleId":"themed","context":{"theme":"snow","year":2024,"count":12}}"#.utf8)
    let memory = try #require(Memory(id: FeatureMemoriesTests.memory(1).id, kind: .rule, data: written, photos: [photo(1)]))
    let facts = MusicFacts(memory)
    #expect(facts.rule == "themed" && facts.theme == "snow" && facts.track == "frost")
    let summer = Data(#"{"ruleId":"season_recap","context":{"season":"summer"}}"#.utf8)
    #expect(MusicFacts(try #require(Memory(id: memory.id, kind: .rule, data: summer, photos: [photo(1)]))).track == "summer")
    #expect(MusicFacts(try #require(Memory(id: memory.id, kind: .onThisDay, data: Data("[]".utf8), photos: [photo(1)]))).rule == nil)
  }

  /// Four photos of a known size: the first alone, then three on a page.
  @MainActor private func shared(isCollage: Bool = true) throws -> MemoryPlay {
    let photos = (0..<4).map { k in
      var one = photo(Int64(k + 1))
      (one.facts.width, one.facts.height) = (4000, 3000)
      one.localDateTime = Int64(k) * 3_600_000
      return one
    }
    let play = MemoryPlay([FeatureMemoriesTests.memory(1, photos: photos)], at: 0, isCollage: isCollage)
    play.isReady = true
    return play
  }

  @MainActor @Test func aPhotoThatIsJoinedIsUpForHalfTheTime() throws {
    let play = try shared()
    #expect(play.pages(0).map(\.count) == [1, 3] && play.seconds == 5 && play.isJoined == (false, false))
    _ = play.next()
    #expect(play.seconds == 2.5 && play.isJoined == (true, false) && play.page(of: play.photo, in: 0) == 1)
    _ = play.next()
    #expect(play.seconds == 2.5 && play.isJoined == (true, true))
    _ = play.next()
    #expect(play.seconds == 5 && play.isJoined == (false, true) && play.next() == .done)
  }

  @MainActor @Test func withTheCollageOffEveryPhotoIsOnItsOwnForItsWholeTime() throws {
    let play = try shared(isCollage: false)
    #expect(play.pages(0) == (0..<4).map { CollagePage(kind: .single, start: $0, count: 1) })
    _ = play.next()
    #expect(play.seconds == 5 && play.isJoined == (false, false) && play.page(of: play.photo, in: 0) == 1)
  }

  @MainActor @Test func theMusicDecidesOnceHowLongAPhotoStays() throws {
    let play = try shared()
    var asked: [Double] = []
    play.stay = {
      asked.append($0)
      return $0 - 1
    }
    var passed = 0.0
    while play.photo == 0, passed < 10 {
      passed += 0.05
      _ = play.tick(0.05)
    }
    #expect(asked == [5] && abs(passed - 4) < 0.11)
    _ = play.tick(0.05)
    #expect(asked == [5, 2.5])
  }

  @MainActor @Test func theLoopIsPickedUntilOneIsChosen() throws {
    let name = "memory-music-\(UUID())", defaults = try #require(UserDefaults(suiteName: name))
    defer { defaults.removePersistentDomain(forName: name) }
    func new(othersPlay: Bool = false) -> RecapMusic { RecapMusic(defaults, key: "memory.music", picks: true, othersPlay: othersPlay) }
    let quiet = new(othersPlay: true)
    quiet.suggest("neon")
    #expect(quiet.chosen == nil && !quiet.isPicked && quiet.suited?.id == "neon", "another app's music goes on")
    let music = new()
    music.suggest("neon")
    #expect(music.isPicked && music.chosen?.id == "neon")
    music.suggest("stars")
    #expect(music.chosen?.id == "stars", "the next memory has its own")
    music.choose(nil)
    music.suggest("neon")
    #expect(music.chosen == nil && !new().isPicked)
    music.choosePicked()
    #expect(music.chosen?.id == "neon" && new(othersPlay: true).isPicked, "what was chosen plays")
    #expect(RecapMusic(defaults, othersPlay: false).chosen?.id == "finish", "the recaps keep their own")
  }
}
