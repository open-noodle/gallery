import CoreAPI
import Testing
import UIMotion
@testable import FeatureSlideshow

/// Flutter's `slideshow_controller_test.dart`, case by case: time is moved by the test, as its `pump` does.
@MainActor
struct SlideshowClockTests {
  static let seconds = 5.0
  static let tick = 0.001

  final class FakeShow: SlideshowStage {
    var nextIndex: (Int) -> Int? = { $0 + 1 }
    /// Video slide to the seconds it has played; photos are not in it.
    var videos: [Int: Double] = [:]
    var completed: Set<Int> = []
    var events: [String] = []
    var clock: SlideshowClock!

    init(next: ((Int) -> Int?)? = nil) {
      if let next { nextIndex = next }
      clock = SlideshowClock(seconds: SlideshowClockTests.seconds, start: 0, stage: self)
      clock.start()
    }

    func nextIndex(after index: Int) -> Int? { nextIndex(index) }
    func videoProgress(of index: Int) -> Double? { videos[index] }
    func isVideoCompleted(_ index: Int) -> Bool { completed.contains(index) }
    func playbackChanged(_ index: Int, playing: Bool) { events.append(playing ? "play" : "pause") }
    func show(_ index: Int, from previous: Int) {
      events.append("show \(index)")
      clock.didShow(index)
    }
  }

  @Test func advancesOnceTheSlideDurationPasses() {
    let show = FakeShow()
    show.clock.step(Self.seconds - Self.tick)
    #expect(show.events == ["show 0"])
    show.clock.step(Self.tick * 2)
    #expect(show.events == ["show 0", "show 1"])
  }

  @Test func showsTheSlideTheStageGivesNext() {
    let show = FakeShow { _ in 7 }
    show.clock.step(Self.seconds + Self.tick)
    #expect(show.events == ["show 0", "show 7"])
  }

  @Test func pausesWhenThereIsNoNextSlide() {
    let show = FakeShow { _ in nil }
    show.clock.step(Self.seconds + Self.tick)
    #expect(show.events == ["show 0"])
    #expect(show.clock.isPaused)
  }

  @Test func stopsTheClockWhenPaused() {
    let show = FakeShow()
    show.clock.pause()
    #expect(show.events == ["show 0", "pause"])
    show.clock.step(Self.seconds * 2)
    #expect(show.events == ["show 0", "pause"])
  }

  @Test func continuesTheCurrentSlideWhenResumed() {
    let show = FakeShow()
    show.clock.step(Self.seconds * 0.75)
    show.clock.pause()
    show.clock.resume()
    // A quarter of the slide is left.
    show.clock.step(Self.seconds * 0.25 - Self.tick)
    #expect(show.events == ["show 0", "pause", "play"])
    show.clock.step(Self.tick * 2)
    #expect(show.events == ["show 0", "pause", "play", "show 1"])
  }

  @Test func leavesAVideoThatPlaysAlone() {
    let show = FakeShow()
    show.videos[0] = 0
    for i in 1...3 {
      show.videos[0] = Self.seconds * Double(i)
      show.clock.step(Self.seconds + Self.tick)
    }
    #expect(show.events == ["show 0"])
  }

  @Test func movesPastAStalledVideoOnceTheSlideDurationPasses() {
    let show = FakeShow()
    show.videos[0] = 0
    show.clock.step(Self.seconds - Self.tick)
    #expect(show.events == ["show 0"])
    show.clock.step(Self.tick * 2)
    #expect(show.events == ["show 0", "show 1"])
  }

  @Test func movesAtOnceWhenAVideoEnds() {
    let show = FakeShow()
    show.videos[0] = 0
    show.clock.didCompleteVideo()
    #expect(show.events == ["show 0", "show 1"])
  }

  @Test func staysWhenAVideoEndsWhilePaused() {
    let show = FakeShow()
    show.videos[0] = 0
    show.clock.pause()
    show.clock.didCompleteVideo()
    #expect(show.events == ["show 0", "pause"])
  }

  @Test func movesOnWhenAFinishedVideoIsResumed() {
    let show = FakeShow()
    show.videos[0] = 0
    show.clock.pause()
    show.completed.insert(0)
    #expect(show.events == ["show 0", "pause"])
    show.clock.resume()
    #expect(show.events == ["show 0", "pause", "show 1"])
  }

  @Test func restartsTheTimerOnAFingersChoice() {
    let show = FakeShow()
    show.clock.step(Self.seconds * 0.6)
    show.clock.didShow(2)
    // The new slide gets a whole slide's time.
    show.clock.step(Self.seconds - Self.tick)
    #expect(show.events == ["show 0"])
    show.clock.step(Self.tick * 2)
    #expect(show.events == ["show 0", "show 3"])
  }

  @Test func takesANewNextSlideWhenAskedAgain() {
    let show = FakeShow()
    #expect(show.clock.current == 0 && show.clock.next == 1)
    show.nextIndex = { _ in 7 }
    show.clock.recalculateNext()
    #expect(show.clock.next == 7)
  }

  // MARK: Beyond Flutter's file: what the page tests read off the controller.

  /// `slideshow_page_test.dart`: "should zoom the slide for its duration", "should reverse the zoom direction".
  @Test func theZoomFollowsTheSlidesTimeAndTurnsAroundEachSlide() {
    let show = FakeShow()
    func zoom() -> Double {
      (SlideshowMotion.scale(progress: show.clock.progress, zoomsOut: show.clock.zoomsOut, reduced: false) - 1) / SlideshowMotion.zoom
    }
    #expect(zoom() == 0)
    show.clock.step(Self.seconds * 0.5)
    #expect(abs(zoom() - 0.5) < 0.01)
    show.clock.step(Self.seconds * 0.5 + Self.tick)
    // The slide before zoomed in, so this one starts in and zooms out.
    #expect(abs(zoom() - 1) < 0.01)
    show.clock.step(Self.seconds * 0.3)
    #expect(abs(zoom() - 0.7) < 0.01)
  }

  /// "should not fade when animations are disabled": under reduced motion nothing moves, and the fade is short (spec 5).
  @Test func reducedMotionStillsTheZoomAndShortensTheFade() {
    for p in [0.0, 0.3, 1] {
      #expect(SlideshowMotion.scale(progress: p, zoomsOut: false, reduced: true) == 1)
      #expect(SlideshowMotion.scale(progress: p, zoomsOut: true, reduced: true) == 1)
    }
    #expect(SlideshowMotion.fade(reduced: true) <= Motion.quick && SlideshowMotion.fade(reduced: false) == 0.8)
  }

  /// "should advance the progress bar", "should stop slide movement and progress bar when paused", "should resume slide
  /// from its paused position", "should start the slide timer when navigating to a new slide".
  @Test func theProgressIsTheSlidesShareAndHoldsWhilePaused() {
    let show = FakeShow()
    #expect(show.clock.progress == 0)
    show.clock.step(Self.seconds * 0.45)
    #expect(abs(show.clock.progress - 0.45) < 0.001)
    show.clock.pause()
    show.clock.step(Self.seconds)
    #expect(abs(show.clock.progress - 0.45) < 0.001 && show.clock.current == 0)
    show.clock.resume()
    show.clock.step(Self.seconds * 0.2)
    show.clock.didShow(1)
    #expect(show.clock.progress == 0)
    show.clock.step(Self.seconds * 0.35)
    #expect(abs(show.clock.progress - 0.35) < 0.001)
  }

  /// A video plays as soon as it is shown, so a slideshow paused on a photo plays again with it (Flutter's controller).
  @Test func aVideoShownStartsTheSlideshowAgain() {
    let show = FakeShow()
    show.clock.pause()
    show.clock.didShow(1)
    #expect(show.clock.isPaused)
    show.videos[2] = 0
    show.clock.didShow(2)
    #expect(!show.clock.isPaused)
    show.clock.step(Self.seconds + Self.tick)
    #expect(show.events.last == "show 3")
  }

  /// A new length goes on from the share already shown, as Flutter's `slideDuration` setter.
  @Test func aNewLengthKeepsTheShareAlreadyShown() {
    let show = FakeShow()
    show.clock.step(Self.seconds * 0.5)
    show.clock.seconds = 20
    show.clock.step(9.9)
    #expect(show.events == ["show 0"])
    show.clock.step(0.2)
    #expect(show.events == ["show 0", "show 1"])
  }
}
