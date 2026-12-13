import CoreAPI
import CoreModel
import Foundation
import Testing
import UIMotion
@testable import FeatureMemories

@MainActor
struct MemoryPlayTests {
  private func play(_ memories: [Memory]? = nil, at memory: Int = 0) -> MemoryPlay {
    let play = MemoryPlay(memories ?? [FeatureMemoriesTests.memory(1), FeatureMemoriesTests.memory(2)], at: memory)
    play.isReady = true
    return play
  }

  /// Frames of a 50th of a second, until it moves on. Nil if it does not within `most`.
  private func seconds(_ play: MemoryPlay, most: Double = 60) -> (Double, MemoryPlay.Step)? {
    var passed = 0.0
    while passed < most {
      passed += 0.02
      if let step = play.tick(0.02) { return (passed, step) }
    }
    return nil
  }

  @Test func aPhotoIsUpForFiveSeconds() throws {
    let play = play(), (time, step) = try #require(seconds(play))
    #expect(abs(time - 5) < 0.05 && step == .photo(1) && play.photo == 1 && play.progress == 0)
  }

  /// Whatever the user chose about videos that play by themselves: nothing here knows of it.
  @Test(arguments: [(Int64(800), 3.0), (3_000, 3), (7_500, 7.5), (15_000, 15), (90_000, 15), (nil, 5)])
  func aVideoIsUpForItsLengthWithinBounds(_ milliseconds: Int64?, _ expected: Double) throws {
    let play = play([memory(1, photos: [photo(1, video: milliseconds), photo(2)])]), (time, _) = try #require(seconds(play))
    #expect(abs(time - expected) < 0.05)
  }

  @Test func theLastPhotoEndsItsMemoryAndTheLastMemoryEndsInTheClosingPage() throws {
    let play = play()
    #expect(play.next() == .photo(1) && play.next() == .photo(2) && play.next() == .done)
    #expect(play.photo == 2 && play.progress == 1, "until somebody turns it")
    play.turn(to: 1)
    #expect(play.memory == 1 && play.photo == 0 && play.progress == 0 && play.photo(of: 0) == 2, "the one that leaves keeps its photo")
    play.turn(to: 2)
    #expect(play.hasEnded && play.shown == nil && play.card == 1 && seconds(play) == nil)
    #expect(play.next() == .done)
    play.turn(to: 3)
    #expect(play.memory == 2, "there is nothing beyond")
    play.turn(to: 0)
    #expect(!play.hasEnded && play.photo(of: 2) == 0)
  }

  @Test func backFromTheFirstPhotoStartsItAgain() {
    let play = play(at: 1)
    _ = play.tick(0.1)
    #expect(play.previous() == .again && play.progress == 0 && play.memory == 1)
    _ = play.next()
    #expect(play.previous() == .photo(0))
  }

  @Test func nothingMovesOnWhileItIsHeldCoveredHeardOrNotYetThere() {
    for hold in [\MemoryPlay.isHeld, \.isCovered, \.isHeard] {
      let play = play()
      play[keyPath: hold] = true
      #expect(seconds(play) == nil && play.progress == 0)
      play[keyPath: hold] = false
      #expect(seconds(play) != nil)
    }
    let play = play()
    play.isReady = false
    #expect(seconds(play) == nil)
  }

  @Test func aFingerThatLeavesGoesOnWhereItWas() throws {
    let play = play()
    for _ in 0..<100 { _ = play.tick(0.02) }
    play.isHeld = true
    _ = seconds(play, most: 10)
    play.isHeld = false
    let (time, _) = try #require(seconds(play))
    #expect(abs(time - 3) < 0.05)
  }

  @Test func aPictureThatIsNotHereIsWaitedForButNotForEver() throws {
    let play = play()
    play.wait(true)
    #expect(seconds(play, most: 4) == nil && play.progress == 0)
    play.wait(false)
    #expect(try #require(seconds(play)).0 < 5.05)
    play.wait(true)
    let (time, _) = try #require(seconds(play))
    #expect(abs(time - MemoryTimes.patience - 5) < 0.1)
  }

  @Test func aStallTakesNoPhotoWithIt() {
    let play = play()
    #expect(play.tick(30) == nil && abs(play.progress - 0.02) < 1e-9)
    #expect(play.tick(-1) == nil && abs(play.progress - 0.02) < 1e-9)
  }

  @Test func whatComesNextIsKnownAcrossMemories() {
    let play = play()
    func ids(_ count: Int) -> [Int64] { play.ahead(count).map { $0.facts.ref.row.low } }
    #expect(ids(2) == [11, 12] && ids(4) == [11, 12, 20, 21] && ids(99).count == 5)
    play.turn(to: 2)
    #expect(ids(3).isEmpty)
  }

  @Test func aMemoryHasNoLimit() {
    let play = play([memory(1, photos: (0..<500).map { photo(Int64($0)) })])
    for n in 1..<500 { #expect(play.next() == .photo(n)) }
    #expect(play.next() == .done)
  }

  @Test func whatIsAskedForBeyondItsEndsIsWithin() {
    #expect(MemoryPlay([memory(1)], at: 0, photo: 99).photo == 2)
    #expect(MemoryPlay([memory(1)], at: 9).hasEnded)
    #expect(MemoryPlay([memory(1)], at: -1, photo: -1).photo == 0)
    let none = MemoryPlay([], at: 0)
    #expect(none.hasEnded && none.card == 0 && none.next() == .done)
  }
}
