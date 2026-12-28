@preconcurrency import AVFoundation
import CoreModel
import Foundation
import Observation

/// A video to play, and what it needs while it plays.
public struct CreateVideo: Sendable {
  public let asset: AVAsset
  let keep: (any Sendable)?

  public init(_ asset: AVAsset, keeping keep: (any Sendable)? = nil) { (self.asset, self.keep) = (asset, keep) }
}

/// One video of a film, and the part of it that is shown.
struct FilmClip: Hashable, Identifiable {
  let photo: CreatePhoto
  /// Its place in the film.
  let index: Int
  let part: Film.Clip
  /// When the cross-fade to it begins, in seconds of the film.
  let due: Double
  var id: RemoteId { photo.id }
}

/// What plays one video. `SystemFilmPlayer` is AVPlayer.
@MainActor protocol FilmPlayer: AnyObject {
  /// It has a picture to show, stands where it was told to, or cannot be played.
  var onChange: () -> Void { get set }
  var isReady: Bool { get }
  var hasFailed: Bool { get }
  /// It looks for a place or waits for more of the video: a jump now would only take longer.
  var isBusy: Bool { get }
  var isPlaying: Bool { get }
  var position: Double { get }
  /// Nil until it is known.
  var duration: Double? { get }
  func jump(to seconds: Double)
  func play()
  func pause()
  func setLoudness(_ loudness: Double)
  func close()
}

/// Plays the videos of a film in its preview, in step with the film, as the web's `film-clips.svelte.ts` does. A device plays only a
/// few at once, so there are the ones that are seen and the next: three at most.
@MainActor @Observable
final class FilmClips {
  /// Seconds a video may run ahead of the film or behind it. Every correction is a small jump.
  private static let tolerance = 0.3
  /// How long before it is seen a video is loaded.
  private static let ahead = 5.0

  private(set) var players: [RemoteId: any FilmPlayer] = [:]
  /// Those that have a picture to show. Of the others the still picture stays.
  private(set) var ready: Set<RemoteId> = []
  @ObservationIgnored private var loads: [RemoteId: Task<Void, Never>] = [:]
  /// Where each was told to stand still. Not again: it may never be there to the hair.
  @ObservationIgnored private var places: [RemoteId: Double] = [:]
  @ObservationIgnored private let open: @MainActor (CreatePhoto) async -> (any FilmPlayer)?
  /// One of them changed: it is to be put where the film is.
  @ObservationIgnored var changed: () -> Void = {}

  init(_ open: @escaping @MainActor (CreatePhoto) async -> (any FilmPlayer)?) { self.open = open }

  /// Makes the videos show what the film shows at `time`, and loads the one that is due next.
  func follow(_ clips: [FilmClip], _ shots: [Film.Shot], at time: Double, isPlaying: Bool, isHeard: Bool) {
    let next = clips.filter { $0.due > time && $0.due < time + Self.ahead }.min { $0.due < $1.due }
    var needed: Set<RemoteId> = []
    for clip in clips {
      let shot = shots.first { $0.index == clip.index }
      guard shot != nil || clip.id == next?.id else { continue }
      needed.insert(clip.id)
      guard let player = players[clip.id] else {
        if shot != nil || isPlaying { load(clip.photo) }
        continue
      }
      if let shot {
        show(clip.id, player, clip.part.start + shot.at, isPlaying: isPlaying, loudness: isHeard ? Self.loudness(shot, shots) : 0)
      } else {
        // It waits where it will begin.
        show(clip.id, player, clip.part.start, isPlaying: false, loudness: 0)
      }
    }
    for id in Set(loads.keys).subtracting(needed) { letGo(id) }
  }

  /// The sound fades with the picture.
  private static func loudness(_ shot: Film.Shot, _ shots: [Film.Shot]) -> Double {
    guard let above = shots.last, above != shot else { return shot.opacity }
    return 1 - above.opacity
  }

  private func show(_ id: RemoteId, _ player: any FilmPlayer, _ wanted: Double, isPlaying: Bool, loudness: Double) {
    player.setLoudness(loudness)
    // At its end it stands still.
    let end = player.duration ?? .infinity, at = min(wanted, max(0, end - 0.05)), plays = isPlaying && wanted < end
    let isOff = plays ? abs(player.position - at) > Self.tolerance : abs(player.position - at) > 0.02 && places[id] != at
    if isOff, !player.isBusy {
      places[id] = at
      player.jump(to: at)
    }
    if plays {
      places[id] = nil
      if !player.isPlaying { player.play() }
    } else if player.isPlaying {
      player.pause()
    }
  }

  private func load(_ photo: CreatePhoto) {
    let id = photo.id
    guard loads[id] == nil else { return }
    loads[id] = Task { [weak self, open] in
      let player = await open(photo)
      guard let self, !Task.isCancelled else { return player?.close() ?? () }
      guard let player else { return }
      players[id] = player
      player.onChange = { [weak self, weak player] in
        guard let self, let player, players[id] === player else { return }
        if player.isReady, !player.hasFailed { ready.insert(id) } else { ready.remove(id) }
        changed()
      }
      player.onChange()
    }
  }

  private func letGo(_ id: RemoteId) {
    loads.removeValue(forKey: id)?.cancel()
    players.removeValue(forKey: id)?.close()
    places[id] = nil
    ready.remove(id)
  }

  func pause() { for player in players.values where player.isPlaying { player.pause() } }

  func close() { loads.keys.forEach(letGo) }
}

@MainActor final class SystemFilmPlayer: FilmPlayer {
  let layer = AVPlayerLayer()
  var onChange: () -> Void = {}
  private let player = AVPlayer()
  private let video: CreateVideo
  private var watches: [NSKeyValueObservation] = []
  private var isJumping = false

  init(_ video: CreateVideo) {
    self.video = video
    let item = AVPlayerItem(asset: video.asset)
    player.isMuted = true
    player.actionAtItemEnd = .pause
    player.allowsExternalPlayback = false
    layer.player = player
    watches = [
      item.observe(\.status) { [weak self] _, _ in Task { @MainActor in self?.onChange() } },
      layer.observe(\.isReadyForDisplay) { [weak self] _, _ in Task { @MainActor in self?.onChange() } },
    ]
    player.replaceCurrentItem(with: item)
  }

  var isReady: Bool { layer.isReadyForDisplay }
  var hasFailed: Bool { player.currentItem?.status == .failed }
  var isBusy: Bool { isJumping || player.timeControlStatus == .waitingToPlayAtSpecifiedRate }
  var isPlaying: Bool { player.timeControlStatus != .paused }
  var position: Double { player.currentTime().seconds }
  var duration: Double? { player.currentItem.flatMap { $0.duration.isNumeric ? $0.duration.seconds : nil } }

  func jump(to seconds: Double) {
    isJumping = true
    player.seek(to: CMTime(seconds: seconds, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] _ in
      Task { @MainActor in
        self?.isJumping = false
        self?.onChange()
      }
    }
  }

  func play() { player.play() }
  func pause() { player.pause() }

  func setLoudness(_ loudness: Double) {
    let volume = Float(loudness)
    if player.volume != volume { player.volume = volume }
    if player.isMuted != (loudness == 0) { player.isMuted = loudness == 0 }
  }

  func close() {
    watches.forEach { $0.invalidate() }
    watches = []
    player.pause()
    player.replaceCurrentItem(with: nil)
    layer.player = nil
  }
}
