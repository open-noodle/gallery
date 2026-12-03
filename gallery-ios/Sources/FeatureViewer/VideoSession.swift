import CoreModel
import Foundation
import GalleryImages
import Observation
import UIMotion

/// What plays. `SystemPlayer` is AVPlayer.
@MainActor public protocol ViewerPlayer: AnyObject {
  var onEvent: (PlayerEvent) -> Void { get set }
  var isMuted: Bool { get set }
  var loops: Bool { get set }
  func load(_ video: PlayableVideo)
  func play()
  func pause()
  func seek(to seconds: Double)
  /// Lets go of everything. It is not used again.
  func close()
}

public enum PlayerEvent: Equatable, Sendable {
  case ready(duration: Double)
  case at(Double)
  case playing, paused
  case ended
  case failed
}

/// How a video sounds. `automatic` follows the silent switch; once the user turned the sound on it plays whatever the switch
/// says (spec 4.7).
public enum ViewerSound: Equatable, Sendable {
  case automatic, on, off
  public var toggled: ViewerSound { self == .off ? .on : .off }

  /// How the next video starts: what the button last chose, else muted if the settings say so (29.1).
  public static func starting(_ chosen: ViewerSound, _ settings: ViewerSettings) -> ViewerSound {
    chosen == .automatic && settings.startsMuted ? .off : chosen
  }
}

/// The device around a video that plays.
@MainActor public protocol PlaybackSurroundings: AnyObject {
  /// Sound goes on, by the rules of `sound`, or is let go of.
  func audio(_ sound: ViewerSound, active: Bool)
  func keepScreenOn(_ on: Bool)
}

/// Time, so that a test can stop it.
@MainActor public protocol ViewerClock: AnyObject {
  /// The result ends it.
  @discardableResult
  func after(_ seconds: Double, _ work: @escaping @MainActor () -> Void) -> () -> Void
}

@MainActor public final class SystemClock: ViewerClock {
  public init() {}
  public func after(_ seconds: Double, _ work: @escaping @MainActor () -> Void) -> () -> Void {
    let item = DispatchWorkItem { MainActor.assumeIsolated(work) }
    DispatchQueue.main.asyncAfter(deadline: .now() + seconds, execute: item)
    return { item.cancel() }
  }
}

/// One video while it is the photo in front. The Flutter app's rules (`video_player_provider.dart`).
@MainActor @Observable public final class VideoSession {
  public enum Status: Equatable, Sendable { case loading, paused, playing, buffering, completed, failed }

  public private(set) var status = Status.loading
  public private(set) var position = 0.0
  public private(set) var duration = 0.0
  /// The first picture is there to be shown.
  public private(set) var isReady = false
  public var sound: ViewerSound {
    didSet {
      guard sound != oldValue else { return }
      player.isMuted = sound == .off
      if plays { surroundings.audio(sound, active: true) }
    }
  }

  @ObservationIgnored private let player: any ViewerPlayer
  @ObservationIgnored private let surroundings: any PlaybackSurroundings
  @ObservationIgnored private let clock: any ViewerClock
  @ObservationIgnored private let autoplay: Bool
  @ObservationIgnored private var stall: (() -> Void)?
  @ObservationIgnored private var seeking: (() -> Void)?
  /// Who keeps it from playing: each of them has to let it go on.
  @ObservationIgnored private var holds = Set<Hold>()
  /// It goes on when nobody holds it any more.
  @ObservationIgnored private var resumes = false
  @ObservationIgnored private var closed = false

  public enum Hold: Hashable, Sendable {
    /// A finger on the slider.
    case scrub
    case details
    /// The app is not in front, or something covers the viewer.
    case hidden
  }

  public init(
    _ player: any ViewerPlayer, _ surroundings: any PlaybackSurroundings, clock: any ViewerClock, autoplay: Bool, loops: Bool,
    sound: ViewerSound
  ) {
    self.player = player
    self.surroundings = surroundings
    self.clock = clock
    self.autoplay = autoplay
    self.sound = sound
    player.loops = loops
    player.isMuted = sound == .off
    player.onEvent = { [weak self] in self?.happened($0) }
  }

  /// It plays, or would if its bytes were there.
  public var plays: Bool { status == .playing || status == .buffering }

  public func load(_ video: PlayableVideo) {
    guard !closed else { return }
    status = .loading
    isReady = false
    watchStall()
    player.load(video)
  }

  /// There is nothing to play.
  public func fail() { happened(.failed) }

  private func happened(_ event: PlayerEvent) {
    guard !closed else { return }
    switch event {
    case .ready(let seconds):
      duration = seconds.isFinite ? max(0, seconds) : 0
      // It is told again when more of it has come: that starts nothing.
      guard !isReady else { return }
      isReady = true
      if status == .loading || status == .buffering {
        status = .paused
        stopWatching()
      }
      if resumes || autoplay { if holds.isEmpty { play() } else { resumes = true } }
    case .at(let seconds):
      if seeking != nil || position == seconds { return }
      position = seconds
      if status == .buffering { status = .playing }
      if status == .playing { watchStall() }
    case .playing:
      status = .playing
      surroundings.keepScreenOn(true)
      watchStall()
    case .paused:
      quiet()
      if status != .completed, status != .failed { status = .paused }
    case .ended:
      quiet()
      status = .completed
      position = duration
    case .failed:
      quiet()
      status = .failed
    }
  }

  private func quiet() {
    stopWatching()
    surroundings.keepScreenOn(false)
  }

  public func play() {
    guard !closed, status != .failed else { return }
    guard holds.isEmpty else {
      resumes = true
      return
    }
    flushSeek()
    surroundings.audio(sound, active: true)
    player.play()
    watchStall()
  }

  public func pause() {
    resumes = false
    stopWatching()
    player.pause()
    flushSeek()
  }

  /// Play, pause, or again from the start.
  public func toggle() {
    switch status {
    case .paused: play()
    case .playing, .buffering: pause()
    case .completed: restart()
    case .loading: resumes.toggle()
    case .failed: break
    }
  }

  public func restart() {
    position = 0
    player.seek(to: 0)
    status = .paused
    play()
  }

  /// A finger on the slider. The player is asked now and then.
  public func seek(to seconds: Double) {
    let to = min(max(seconds, 0), duration)
    guard isReady, to != position else { return }
    position = to
    if status == .completed { status = .paused }
    guard seeking == nil else { return }
    let player = player
    seeking = clock.after(ViewerTimes.seek) { [weak self] in
      guard let self, seeking != nil else { return }
      seeking = nil
      player.seek(to: position)
    }
  }

  private func flushSeek() {
    guard let waiting = seeking else { return }
    waiting()
    seeking = nil
    player.seek(to: position)
  }

  /// It stops, and goes on as it was when nobody holds it any more.
  public func hold(_ why: Hold) {
    guard !closed, holds.insert(why).inserted, holds.count == 1 else { return }
    let was = plays
    stopWatching()
    player.pause()
    flushSeek()
    resumes = was || resumes
  }

  public func release(_ why: Hold) {
    guard !closed, holds.remove(why) != nil, holds.isEmpty, resumes else { return }
    resumes = false
    play()
  }

  /// Another photo is in front, or none.
  public func close() {
    guard !closed else { return }
    closed = true
    stopWatching()
    seeking?()
    seeking = nil
    player.onEvent = { _ in }
    player.close()
    surroundings.keepScreenOn(false)
    surroundings.audio(sound, active: false)
  }

  private func watchStall() {
    stall?()
    stall = clock.after(ViewerTimes.stalled) { [weak self] in
      guard let self, status == .playing || status == .loading else { return }
      status = .buffering
    }
  }

  private func stopWatching() {
    stall?()
    stall = nil
  }

  /// 0:07, 12:34, 1:02:03.
  public static func time(_ seconds: Double) -> String {
    let s = Int(max(0, seconds.isFinite ? seconds : 0).rounded(.down))
    func two(_ n: Int) -> String { n < 10 ? "0\(n)" : "\(n)" }
    return s >= 3600 ? "\(s / 3600):\(two(s / 60 % 60)):\(two(s % 60))" : "\(s / 60):\(two(s % 60))"
  }
}
