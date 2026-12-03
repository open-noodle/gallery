import CoreAPI
import Foundation

/// What a slideshow's screen does for its clock (Flutter's `SlideshowDelegate`).
@MainActor public protocol SlideshowStage: AnyObject {
  /// The slide after `index`; nil ends the slideshow there.
  func nextIndex(after index: Int) -> Int?
  /// Seconds a video slide has played; nil for a photo.
  func videoProgress(of index: Int) -> Double?
  func isVideoCompleted(_ index: Int) -> Bool
  /// The slideshow started or stopped: a video plays or pauses with it.
  func playbackChanged(_ index: Int, playing: Bool)
  /// Shows `index` in place of `previous`, and calls `didShow(index)` once it is on screen.
  func show(_ index: Int, from previous: Int)
}

/// The slideshow's clock (37.1), as Flutter's `SlideshowController`: one slide's time, then the next. Stepped by whoever
/// draws, so a test moves time itself.
@MainActor public final class SlideshowClock {
  public private(set) var current: Int
  /// Nil: the slideshow ends after this slide.
  public private(set) var next: Int?
  /// By the user, or because it reached its end.
  public private(set) var isPaused = false
  /// Every other slide zooms out, so that two never jump between sizes.
  public private(set) var zoomsOut = true
  /// Of the slide's time, 0 to 1.
  public private(set) var progress = 0.0
  /// A new length goes on from the share of the slide already shown, at the new pace.
  public var seconds: Double
  public var onChange: () -> Void = {}
  private var isRunning = false
  private var lastVideoPosition = 0.0
  private weak var stage: (any SlideshowStage)?

  public init(seconds: Double, start: Int, stage: any SlideshowStage) {
    self.seconds = seconds
    current = start
    next = start
    self.stage = stage
  }

  /// The first slide, then on by itself.
  public func start() { goToNext() }

  /// Moves time on. True while the clock runs.
  @discardableResult public func step(_ elapsed: Double) -> Bool {
    guard isRunning, !isPaused else { return false }
    progress = min(1, progress + max(elapsed, 0) / max(seconds, 0.1))
    onChange()
    if progress >= 1 {
      isRunning = false
      elapsedSlide()
    }
    return isRunning
  }

  public func pause() {
    isPaused = true
    isRunning = false
    stage?.playbackChanged(current, playing: false)
    onChange()
  }

  /// Where it was paused; a video that ended there moves on.
  public func resume() {
    isPaused = false
    onChange()
    if stage?.isVideoCompleted(current) == true {
      goToNext()
      return
    }
    if progress >= 1 { progress = 0 }
    isRunning = true
    stage?.playbackChanged(current, playing: true)
  }

  /// The next slide now. Without one the slideshow stops where it is.
  public func goToNext() {
    isRunning = false
    guard let target = next else {
      isPaused = true
      onChange()
      return
    }
    stage?.show(target, from: current)
  }

  /// `index` is on screen, by the clock or by a finger.
  public func didShow(_ index: Int) {
    current = index
    next = stage?.nextIndex(after: index)
    zoomsOut.toggle()
    // A video plays when it is shown, so the slideshow plays with it.
    if stage?.videoProgress(of: index) != nil { isPaused = false }
    lastVideoPosition = stage?.videoProgress(of: index) ?? 0
    progress = 0
    isRunning = !isPaused
    onChange()
  }

  /// The video on screen reached its end.
  public func didCompleteVideo() {
    if !isPaused { goToNext() }
  }

  /// The settings changed: another direction or repeat may mean another next slide.
  public func recalculateNext() {
    next = stage?.nextIndex(after: current)
    onChange()
  }

  /// A video that still plays keeps its slide for another round; one that stalled is left.
  private func elapsedSlide() {
    if let position = stage?.videoProgress(of: current), position != lastVideoPosition {
      lastVideoPosition = position
      progress = 0
      isRunning = true
      return
    }
    goToNext()
  }
}
