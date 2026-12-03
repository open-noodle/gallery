import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import FeatureViewer

// Live Text (40.1 to 40.3). Apple's recognition may be missing on a simulator and is never on the Mac, so a fake reader stands
// in; what only a device shows (the marks, the menu, Look Up, VoiceOver on the lines) is in the slice's report.

/// Reads what it is told to find; `held` keeps a reading open until released, so a test can change the photo meanwhile.
private final class FakeReader: LiveTextReader {
  struct State {
    var started: [Int] = []
    var cancelled = 0
    var finished = 0
    var held = false
    var found: LiveTextFound = .text
  }

  let state = Mutex(State())

  func read(_ picture: CGImage) async throws -> LiveTextReading {
    let pixels = picture.width * picture.height
    state.withLock { $0.started.append(pixels) }
    while state.withLock({ $0.held }) {
      do { try await Task.sleep(for: .milliseconds(5)) } catch {
        state.withLock { $0.cancelled += 1 }
        throw error
      }
    }
    let found = state.withLock {
      $0.finished += 1
      return $0.found
    }
    return LiveTextReading(found: found, pixels: pixels)
  }

  var started: [Int] { state.withLock { $0.started } }
  var cancelled: Int { state.withLock { $0.cancelled } }
  func hold(_ on: Bool) { state.withLock { $0.held = on } }
  func find(_ f: LiveTextFound) { state.withLock { $0.found = f } }
}

private func picture(_ side: Int) -> CGImage {
  let c = CGContext(
    data: nil, width: side, height: side, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpaceCreateDeviceRGB(),
    bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
  return c!.makeImage()!
}

private func photo(_ n: Int64, hash: UInt8 = 1) -> ViewerRow {
  var r = ViewerRow(ref: AssetRef(row: RowKey(low: n), remote: RemoteId(high: 1, low: UInt64(n)))!, createdAt: 0)
  r.thumbHash = Data([hash])
  r.width = 400
  r.height = 400
  return r
}

private let on = ViewerSettings()

@MainActor private func until(_ what: String, _ condition: () -> Bool) async throws {
  let end = ContinuousClock.now + .seconds(10)
  while !condition() {
    try #require(ContinuousClock.now < end, "waited for \(what)")
    try await Task.sleep(for: .milliseconds(5))
  }
}

@MainActor struct LiveTextReadsTests {
  /// What the viewer was handed, in order: the pixels of each reading, 0 for none.
  final class Seen {
    var all: [Int] = []
    var last: LiveTextReading?
  }

  private func reads(_ reader: FakeReader?) -> (LiveTextReads, Seen) {
    let r = LiveTextReads(reader, memory: LiveTextMemory()), seen = Seen()
    r.onReading = { reading in
      seen.all.append(reading?.pixels ?? 0)
      seen.last = reading
    }
    return (r, seen)
  }

  @Test func thePhotoInFrontIsReadOnceAndKeptInMemory() async throws {
    let reader = FakeReader()
    let (r, seen) = reads(reader)
    r.picture(picture(100), of: photo(1), settings: on, lockedView: false)
    try await until("a reading") { seen.last != nil }
    #expect(seen.last?.found == .text && r.memory.count == 1)
    r.stop()
    r.picture(picture(100), of: photo(1), settings: on, lockedView: false)
    #expect(seen.last?.found == .text && reader.started == [10_000])
  }

  @Test func anotherPhotoCancelsTheLastReadingWhichNeverArrives() async throws {
    let reader = FakeReader()
    reader.hold(true)
    let (r, seen) = reads(reader)
    r.picture(picture(100), of: photo(1), settings: on, lockedView: false)
    try await until("the first reading starts") { reader.started.count == 1 }
    r.picture(picture(50), of: photo(2), settings: on, lockedView: false)
    try await until("the first is cancelled") { reader.cancelled == 1 }
    try await until("the second starts") { reader.started.count == 2 }
    reader.hold(false)
    try await until("the second arrives") { seen.last != nil }
    #expect(seen.all.filter { $0 != 0 } == [2_500])
    #expect(r.memory.reading(LiveTextVersion(photo(1))) == nil)
  }

  @Test func whatIsBeingReadIsDroppedWhenThePhotoLeavesTheFront() async throws {
    let reader = FakeReader()
    reader.hold(true)
    let (r, seen) = reads(reader)
    r.picture(picture(100), of: photo(1), settings: on, lockedView: false)
    try await until("a reading starts") { reader.started.count == 1 }
    r.stop()
    try await until("it is cancelled") { reader.cancelled == 1 }
    reader.hold(false)
    #expect(!r.isReading && seen.last == nil && r.memory.count == 0)
  }

  /// The zoom's sharper picture is read again and its reading kept; the fitted one afterwards is not read.
  @Test func aSharperPictureIsReadAgainASmallerOneIsNot() async throws {
    let reader = FakeReader()
    let (r, seen) = reads(reader)
    r.picture(picture(100), of: photo(1), settings: on, lockedView: false)
    try await until("the fitted reading") { seen.last?.pixels == 10_000 }
    r.picture(picture(300), of: photo(1), settings: on, lockedView: false)
    try await until("the sharp reading") { seen.last?.pixels == 90_000 }
    r.picture(picture(100), of: photo(1), settings: on, lockedView: false)
    #expect(reader.started == [10_000, 90_000] && seen.last?.pixels == 90_000)
    // While the sharper one is read the fitted reading still shows: nothing is taken away.
    #expect(!seen.all.dropFirst().contains(0))
  }

  @Test func anEditIsANewVersionAndIsReadAgain() async throws {
    let reader = FakeReader()
    let (r, seen) = reads(reader)
    r.picture(picture(100), of: photo(1), settings: on, lockedView: false)
    try await until("the first reading") { seen.last != nil }
    reader.find([])
    var edited = photo(1, hash: 2)
    edited.isEdited = true
    r.picture(picture(100), of: edited, settings: on, lockedView: false)
    try await until("the edit's reading") { seen.last?.found == [] }
    #expect(reader.started.count == 2 && r.memory.count == 2)
  }

  /// 40.3 and 30.4: a locked photo is never read and nothing of it is kept, wherever it is shown.
  @Test func lockedPhotosAreNeverReadNorKept() async throws {
    let reader = FakeReader()
    let (r, seen) = reads(reader)
    var locked = photo(1)
    locked.visibility = .locked
    r.picture(picture(100), of: locked, settings: on, lockedView: false)
    #expect(!r.isReading)
    r.picture(picture(100), of: photo(2), settings: on, lockedView: true)
    #expect(!r.isReading && reader.started.isEmpty && r.memory.count == 0 && seen.all == [0, 0])
    // Read before it was locked: locking it takes its reading away.
    r.picture(picture(100), of: photo(3), settings: on, lockedView: false)
    try await until("a reading") { r.memory.count == 1 }
    var now = photo(3)
    now.visibility = .locked
    r.picture(picture(100), of: now, settings: on, lockedView: false)
    #expect(r.memory.count == 0 && seen.last == nil)
  }

  @Test func theSwitchVideosAndMovingPicturesReadNothing() {
    let reader = FakeReader()
    let (r, seen) = reads(reader)
    var off = ViewerSettings()
    off.liveText = false
    // Checked at once: a reading would have started its task by the time `picture` returns.
    r.picture(picture(100), of: photo(1), settings: off, lockedView: false)
    #expect(!r.isReading)
    var video = photo(2)
    video.isVideo = true
    r.picture(picture(100), of: video, settings: on, lockedView: false)
    #expect(!r.isReading)
    var gif = photo(3)
    gif.isAnimated = true
    r.picture(picture(100), of: gif, settings: on, lockedView: false)
    #expect(!r.isReading && reader.started.isEmpty && seen.all == [0, 0, 0])
    // A Live Photo's still picture is read; holding it still plays its motion where there is no text.
    var live = photo(4)
    live.isDeviceLive = true
    #expect(LiveTextEligibility.reads(live, settings: on, lockedView: false))
  }

  /// A device without Apple's recognition: nothing is read and the server's boxes stay.
  @Test func withoutRecognitionNothingIsRead() {
    let (r, seen) = reads(nil)
    r.picture(picture(100), of: photo(1), settings: on, lockedView: false)
    #expect(seen.all == [0] && LiveTextScene(found: []).serverBoxes)
  }

  @Test func memoryKeepsTheLatestFewAndTheLargerOfTwo() {
    let m = LiveTextMemory()
    for n in 0..<40 { m.keep(LiveTextReading(found: .text, pixels: 1), LiveTextVersion(photo(Int64(n)))) }
    #expect(m.count == LiveTextMemory.most)
    #expect(m.reading(LiveTextVersion(photo(0))) == nil && m.reading(LiveTextVersion(photo(39))) != nil)
    let v = LiveTextVersion(photo(39))
    m.keep(LiveTextReading(found: [], pixels: 9), v)
    m.keep(LiveTextReading(found: .text, pixels: 4), v)
    #expect(m.reading(v)?.pixels == 9)
    m.clear()
    #expect(m.count == 0)
  }
}

/// What shows when, from the truth table of 40.3 and 40.2.
struct LiveTextRulesTests {
  /// Of every scene, the only ones with the button: something found, controls up, no pinch, the photo at rest.
  @Test func theButtonShowsOnlyAtRestWithSomethingFound() {
    var shown: Set<String> = []
    for found in [LiveTextFound(), .text, .lookUp, [.text, .lookUp]] {
      for controls in [false, true] {
        for pinching in [false, true] {
          for away in [false, true] {
            for highlighted in [false, true] {
              let s = LiveTextScene(found: found, controls: controls, pinching: pinching, away: away, highlighted: highlighted)
              if s.showsButton { shown.insert("\(found.rawValue) \(controls) \(pinching) \(away) \(highlighted)") }
              #expect(s.interactive == (!found.isEmpty && !away))
              // 40.2: Live Text owns the photo where it reads text, whether or not its button shows.
              #expect(s.serverBoxes == !found.contains(.text))
            }
          }
        }
      }
    }
    // Found (1 text, 2 Look Up, 3 both), controls, pinching, away, highlighted.
    #expect(shown == [
      "1 true false false false", "1 true false false true", "2 true false false false", "2 true false false true",
      "3 true false false false", "3 true false false true",
    ])
  }

  /// The controls the button follows hide for zoom, a pull, a flight home and the details, and for nothing VoiceOver needs.
  @Test func notDuringZoomPullFlightOrDetails() {
    var c = ViewerControls()
    func scene(_ c: ViewerControls) -> LiveTextScene { LiveTextScene(found: .text, controls: c.visible, away: c.away) }
    #expect(scene(c).showsButton)
    c.zoomed = true
    #expect(!scene(c).showsButton)
    c.zoomed = false
    c.away = true
    #expect(!scene(c).showsButton && !scene(c).interactive)
    c.away = false
    c.details = 0.6
    #expect(!scene(c).showsButton)
    c.details = 0
    c.show(false)
    #expect(!scene(c).showsButton)
    c.assisted = true
    #expect(scene(c).showsButton)
  }

  @Test func touchesGoToLiveTextOnlyWhereItOffersSomething() {
    let plain = LiveTextScene(found: .text, controls: true)
    var marked = plain
    marked.highlighted = true
    // The button is Live Text's.
    #expect(plain.claims(.tap, onButton: true, onItem: false, onText: false, selecting: false))
    // Unmarked, a tap on text shows or hides the controls and a double tap zooms; a hold selects it.
    #expect(!plain.claims(.tap, onButton: false, onItem: true, onText: true, selecting: false))
    #expect(!plain.claims(.doubleTap, onButton: false, onItem: true, onText: true, selecting: false))
    #expect(plain.claims(.hold, onButton: false, onItem: true, onText: true, selecting: false))
    // Marked, a tap on a line is the line's.
    #expect(marked.claims(.tap, onButton: false, onItem: true, onText: true, selecting: false))
    #expect(!marked.claims(.tap, onButton: false, onItem: false, onText: false, selecting: false))
    // A pull starts anywhere but on a selection; holding where there is no text plays a Live Photo.
    #expect(!plain.claims(.pull, onButton: false, onItem: true, onText: true, selecting: false))
    #expect(plain.claims(.pull, onButton: false, onItem: true, onText: true, selecting: true))
    #expect(!plain.claims(.hold, onButton: false, onItem: false, onText: false, selecting: false))
    // Nothing found, or the photo lifted: nothing is Live Text's.
    #expect(!LiveTextScene().claims(.tap, onButton: true, onItem: true, onText: true, selecting: true))
    #expect(!LiveTextScene(found: .text, away: true).claims(.hold, onButton: true, onItem: true, onText: true, selecting: true))
  }
}
