#if canImport(UIKit)
import AVFoundation
import CoreModel
import GalleryImages
import GalleryStrings
import SwiftUI
import UIDesign

/// A video on its card: a play button in the middle plays it there, and the same button pauses
/// it. Nothing is fetched until it is asked for; it stops when the card goes.
struct CardVideo: View {
  let asset: CleanupAsset
  let load: @Sendable (CleanupAsset) async -> PlayableVideo?
  /// All of it is shown, else it fills the card.
  var fit = false
  /// Counts up where something other than the button plays or pauses it: VoiceOver sees a series card as one.
  var toggles = 0
  @State private var clip: CardClip?
  @State private var isLoading = false
  @State private var failed = false
  @Environment(\.strings) private var tr

  var body: some View {
    ZStack {
      if let clip { CardPlayerView(player: clip.player, fit: fit).allowsHitTesting(false) }
      Button(action: toggle) {
        ZStack {
          Circle().fill(.black.opacity(0.45)).frame(width: 64, height: 64)
          if isLoading {
            ProgressView().tint(.white)
          } else {
            Image(systemName: failed ? "exclamationmark.triangle.fill" : clip?.isPlaying == true ? "pause.fill" : "play.fill")
              .font(.title.weight(.semibold)).foregroundStyle(.white)
          }
        }
        .contentShape(Circle())
        // Out of the way while it plays; there for a tap all the same.
        .opacity(clip?.isPlaying == true ? 0.55 : 1)
      }
      .buttonStyle(.plain)
      .disabled(isLoading)
      .accessibilityLabel(tr(clip?.isPlaying == true ? S.pause : S.play))
      .accessibilityIdentifier("cleanup-video-play")
    }
    // The whole card: the button stands in its middle, not where the card's words are.
    .frame(maxWidth: .infinity, maxHeight: .infinity)
    .onDisappear { clip?.stop() }
    .onChange(of: toggles) { if !isLoading { toggle() } }
  }

  private func toggle() {
    if let clip {
      clip.toggle()
      return
    }
    isLoading = true
    failed = false
    Task {
      let video = await load(asset)
      isLoading = false
      guard let video else {
        failed = true
        return
      }
      let made = CardClip(video)
      clip = made
      made.toggle()
    }
  }
}

/// One player for one card's video, with what keeps its stream open.
@MainActor @Observable
final class CardClip {
  let player = AVPlayer()
  private(set) var isPlaying = false
  @ObservationIgnored private let video: PlayableVideo
  @ObservationIgnored private var ended: (any NSObjectProtocol)?

  init(_ video: PlayableVideo) {
    self.video = video
    let item = AVPlayerItem(asset: video.asset)
    player.replaceCurrentItem(with: item)
    player.actionAtItemEnd = .pause
    ended = NotificationCenter.default.addObserver(forName: AVPlayerItem.didPlayToEndTimeNotification, object: item, queue: .main) {
      [weak self] _ in MainActor.assumeIsolated { self?.isPlaying = false }
    }
  }

  isolated deinit {
    if let ended { NotificationCenter.default.removeObserver(ended) }
  }

  func toggle() {
    if isPlaying {
      player.pause()
      isPlaying = false
      return
    }
    // From the start again once it has ended.
    if let item = player.currentItem, item.duration.isNumeric, player.currentTime() >= item.duration {
      player.seek(to: .zero)
    }
    player.play()
    isPlaying = true
  }

  func stop() {
    player.pause()
    isPlaying = false
  }
}

/// The picture of a player, on the card as its photo is.
private struct CardPlayerView: UIViewRepresentable {
  let player: AVPlayer
  let fit: Bool

  final class Surface: UIView {
    let playerLayer = AVPlayerLayer()

    override init(frame: CGRect) {
      super.init(frame: frame)
      layer.addSublayer(playerLayer)
    }

    required init?(coder: NSCoder) { nil }

    override func layoutSubviews() {
      super.layoutSubviews()
      CATransaction.begin()
      CATransaction.setDisableActions(true)
      playerLayer.frame = bounds
      CATransaction.commit()
    }
  }

  func makeUIView(context: Context) -> Surface {
    let view = Surface()
    view.playerLayer.videoGravity = fit ? .resizeAspect : .resizeAspectFill
    view.playerLayer.player = player
    view.backgroundColor = .clear
    return view
  }

  func updateUIView(_ view: Surface, context: Context) {
    if view.playerLayer.player !== player { view.playerLayer.player = player }
  }
}
#endif
