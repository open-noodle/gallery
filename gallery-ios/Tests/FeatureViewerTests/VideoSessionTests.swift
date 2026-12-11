@preconcurrency import AVFoundation
import CoreModel
import Foundation
import GalleryImages
import Testing
@testable import FeatureViewer

@MainActor private final class Player: ViewerPlayer {
  var onEvent: (PlayerEvent) -> Void = { _ in }
  var isMuted = false
  var loops = false
  var calls: [String] = []
  func load(_ video: PlayableVideo) { calls.append("load") }
  func play() {
    calls.append("play")
    onEvent(.playing)
  }

  func pause() {
    calls.append("pause")
    onEvent(.paused)
  }

  func seek(to seconds: Double) { calls.append("seek \(seconds)") }
  func close() { calls.append("close") }
  func count(_ what: String) -> Int { calls.filter { $0 == what }.count }
}

@MainActor private final class Around: PlaybackSurroundings {
  var sound: ViewerSound?
  var isActive = false
  var screenOn = false
  func audio(_ s: ViewerSound, active: Bool) {
    sound = s
    isActive = active
  }

  func keepScreenOn(_ on: Bool) { screenOn = on }
}

/// Stands still until it is moved.
@MainActor final class Stopped: ViewerClock {
  private var now = 0.0
  private var next = 0
  private var waiting: [Int: (at: Double, work: @MainActor () -> Void)] = [:]

  func after(_ seconds: Double, _ work: @escaping @MainActor () -> Void) -> () -> Void {
    next += 1
    let id = next
    waiting[id] = (now + seconds, work)
    return { [weak self] in MainActor.assumeIsolated { _ = self?.waiting.removeValue(forKey: id) } }
  }

  func move(_ seconds: Double) {
    let end = now + seconds
    while let first = waiting.filter({ $0.value.at <= end }).min(by: { ($0.value.at, $0.key) < ($1.value.at, $1.key) }) {
      waiting[first.key] = nil
      now = first.value.at
      first.value.work()
    }
    now = end
  }

  var isEmpty: Bool { waiting.isEmpty }
}

/// One video in front (15.3; `video_player_provider.dart`, `bottom_bar_test.dart`).
@MainActor struct VideoSessionTests {
  private let player = Player(), around = Around(), clock = Stopped()
  private let video = PlayableVideo(AVURLAsset(url: URL(fileURLWithPath: "/nothing.mp4")))

  private func session(autoplay: Bool = true, loops: Bool = true, sound: ViewerSound = .automatic) -> VideoSession {
    VideoSession(player, around, clock: clock, autoplay: autoplay, loops: loops, sound: sound)
  }

  private func playing() -> VideoSession {
    let s = session()
    s.load(video)
    player.onEvent(.ready(duration: 10))
    #expect(s.status == .playing)
    return s
  }

  @Test func itPlaysByItselfWhenItIsReadyIfThatIsWanted() {
    #expect(playing().duration == 10 && player.loops)
    let still = session(autoplay: false, loops: false)
    still.load(video)
    player.onEvent(.ready(duration: 10))
    #expect(still.status == .paused && player.count("play") == 1 && !player.loops)
    still.toggle()
    #expect(still.status == .playing)
  }

  @Test func readyAgainWhenMoreHasComeStartsNothing() {
    let s = playing()
    s.pause()
    player.onEvent(.ready(duration: 12))
    #expect(s.status == .paused && s.duration == 12 && player.count("play") == 1)
  }

  @Test func playPauseAndAgainFromTheStart() {
    let s = playing()
    s.toggle()
    #expect(s.status == .paused)
    s.toggle()
    #expect(s.status == .playing)
    player.onEvent(.at(10))
    player.onEvent(.ended)
    #expect(s.status == .completed && s.position == 10)
    player.onEvent(.paused)
    #expect(s.status == .completed, "a player pauses at its end")
    s.toggle()
    #expect(s.status == .playing && s.position == 0 && player.calls.suffix(2) == ["seek 0.0", "play"])
  }

  @Test func withoutProgressItWaitsAndSaysSo() {
    let s = playing()
    clock.move(0.9)
    #expect(s.status == .playing)
    player.onEvent(.at(1))
    clock.move(0.9)
    #expect(s.status == .playing, "there was some")
    clock.move(0.2)
    #expect(s.status == .buffering && s.plays)
    player.onEvent(.at(2))
    #expect(s.status == .playing)
    s.pause()
    clock.move(5)
    #expect(s.status == .paused, "paused, nothing is waited for")
  }

  @Test func itLoadsForASecondBeforeItSaysThatItWaits() {
    let s = session()
    s.load(video)
    clock.move(0.9)
    #expect(s.status == .loading)
    clock.move(0.2)
    #expect(s.status == .buffering)
  }

  @Test func aScrubAsksThePlayerNowAndThenAndShowsItsPlaceAtOnce() {
    let s = playing()
    s.hold(.scrub)
    #expect(s.status == .paused)
    for k in 1...5 { s.seek(to: Double(k)) }
    #expect(s.position == 5 && !player.calls.contains { $0.hasPrefix("seek") })
    player.onEvent(.at(0.3))
    #expect(s.position == 5, "where the player still is does not pull it back")
    clock.move(0.15)
    #expect(player.calls.last == "seek 5.0")
    s.seek(to: 7)
    s.release(.scrub)
    #expect(s.status == .playing && player.calls.suffix(2) == ["seek 7.0", "play"], "the last place first")
    clock.move(1)
    #expect(player.calls.filter { $0.hasPrefix("seek") }.count == 2)
  }

  @Test func aScrubOfAPausedVideoLeavesItPaused() {
    let s = playing()
    s.pause()
    s.hold(.scrub)
    s.seek(to: 4)
    s.release(.scrub)
    clock.move(1)
    #expect(s.status == .paused && player.calls.last == "seek 4.0")
  }

  @Test func placesOutsideTheVideoAreItsEnds() {
    let s = playing()
    s.seek(to: 99)
    #expect(s.position == 10)
    s.seek(to: -1)
    #expect(s.position == 0)
    let none = session()
    none.seek(to: 3)
    #expect(none.position == 0, "nothing is there yet")
  }

  @Test func detailsAndTheAppGoingAwayStopItAndBothHaveToLetItGoOn() {
    let s = playing()
    s.hold(.details)
    s.hold(.hidden)
    s.hold(.hidden)
    #expect(s.status == .paused && player.count("pause") == 1)
    s.release(.details)
    #expect(s.status == .paused)
    s.release(.hidden)
    #expect(s.status == .playing)
    s.pause()
    s.hold(.hidden)
    s.release(.hidden)
    #expect(s.status == .paused, "it was not playing")
  }

  @Test func readyWhileItIsHiddenItWaitsForTheViewer() {
    let s = session()
    s.load(video)
    s.hold(.hidden)
    player.onEvent(.ready(duration: 10))
    #expect(player.count("play") == 0)
    s.release(.hidden)
    #expect(s.status == .playing)
  }

  @Test func playWhileItIsHiddenIsForLater() {
    let s = playing()
    s.pause()
    s.hold(.hidden)
    s.play()
    #expect(s.status == .paused)
    s.release(.hidden)
    #expect(s.status == .playing)
  }

  @Test func theScreenStaysOnOnlyWhileItPlays() {
    let s = playing()
    #expect(around.screenOn)
    s.pause()
    #expect(!around.screenOn)
    s.play()
    player.onEvent(.ended)
    #expect(!around.screenOn)
    s.toggle()
    #expect(around.screenOn)
    s.close()
    #expect(!around.screenOn)
  }

  @Test func soundFollowsTheSilentSwitchUntilTheUserTurnsItOn() {
    let s = playing()
    #expect(around.sound == .automatic && around.isActive && !player.isMuted)
    s.sound = s.sound.toggled
    #expect(s.sound == .off && player.isMuted)
    s.sound = s.sound.toggled
    #expect(s.sound == .on && !player.isMuted && around.sound == .on)
    s.close()
    #expect(!around.isActive, "somebody else's music goes on")
    #expect(session(sound: .off).sound == .off && player.isMuted)
  }

  @Test func closedItIsSilentForGood() {
    let s = playing()
    let tell = player.onEvent
    s.close()
    s.close()
    #expect(player.count("close") == 1)
    tell(.playing)
    s.play()
    s.hold(.hidden)
    s.release(.hidden)
    #expect(player.count("play") == 1 && !around.screenOn && clock.isEmpty)
  }

  @Test func whatCannotBePlayedSaysSo() {
    let s = session()
    s.load(video)
    s.fail()
    #expect(s.status == .failed)
    s.toggle()
    s.play()
    #expect(player.count("play") == 0)
  }

  @Test func aDurationNobodyKnowsIsNone() {
    let s = session()
    s.load(video)
    player.onEvent(.ready(duration: .nan))
    #expect(s.duration == 0)
  }

  @Test func timesReadAsTimes() {
    #expect(VideoSession.time(7.9) == "0:07" && VideoSession.time(754) == "12:34" && VideoSession.time(3723) == "1:02:03")
    #expect(VideoSession.time(.nan) == "0:00" && VideoSession.time(-4) == "0:00" && VideoSession.time(.infinity) == "0:00")
  }
}

/// 29.1: the setting decides how a video starts until the sound button is used, which then holds for every video.
struct StartingSoundTests {
  @Test func mutedAtStartOnlyWhileTheButtonWasNotUsed() {
    var settings = ViewerSettings()
    #expect(ViewerSound.starting(.automatic, settings) == .automatic)
    settings.startsMuted = true
    #expect(ViewerSound.starting(.automatic, settings) == .off)
    #expect(ViewerSound.starting(.on, settings) == .on && ViewerSound.starting(.off, settings) == .off)
    settings.startsMuted = false
    #expect(ViewerSound.starting(.off, settings) == .off && ViewerSound.starting(.on, settings) == .on)
  }
}
