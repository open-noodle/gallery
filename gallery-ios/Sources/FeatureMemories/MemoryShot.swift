#if canImport(UIKit)
@preconcurrency import AVFoundation
import CoreAPI
import CoreModel
import UIKit
import UIMotion

/// One photo of a memory: on its own color, drifting while it is up. A video does not drift: it plays over its poster, which
/// stands still, and fades in where the poster is (issue 1422), as on Android. One that shares its slide fills its place there and
/// stands still too.
final class MemoryShot: UIView {
  let photo: MemoryPhoto
  private let pictures: MemoryPictures
  private let video: @Sendable (MemoryPhoto) async -> MemoryVideo?
  private let tone = CAGradientLayer(), shade = CAGradientLayer()
  /// Larger by the drift, about one corner; the picture in it is laid out.
  private let drifter = CALayer(), picture = CALayer()
  private let anchor: CGPoint
  private var ratio: Double
  private let isShared: Bool
  /// The slide it is on, from its own corner.
  private var slide = CGRect.zero
  private var isDrifted = false
  private var screen = CGSize.zero
  private var load: Task<Void, Never>?
  private var player: MemoryClip?
  private var starting: Task<Void, Never>?

  /// It is the one that is seen.
  private(set) var isUp = false
  private var isPictureDone = false
  private var isPlaying = false
  /// The video cannot be had now.
  private(set) var hasNoVideo = false
  var onChange: () -> Void = {}
  private var image: CGImage?

  private var isVideo: Bool { photo.facts.kind == .video }
  /// Nothing more of it is waited for: it is here, or cannot be had.
  var isSettled: Bool { isVideo ? isPlaying || hasNoVideo && isPictureDone : isPictureDone }

  init(
    _ photo: MemoryPhoto, isOdd: Bool, isShared: Bool, isRightToLeft: Bool, _ pictures: MemoryPictures,
    video: @escaping @Sendable (MemoryPhoto) async -> MemoryVideo?
  ) {
    self.photo = photo
    self.isShared = isShared
    self.pictures = pictures
    self.video = video
    let width = Double(photo.facts.width ?? 0), height = Double(photo.facts.height ?? 0)
    ratio = width > 0 && height > 0 ? min(max(width / height, 0.2), 5) : 0
    // Towards the top and where reading ends, or the bottom and where it begins.
    let end: CGFloat = isRightToLeft ? 0 : 1
    anchor = isOdd ? CGPoint(x: end, y: 0) : CGPoint(x: 1 - end, y: 1)
    super.init(frame: .zero)
    clipsToBounds = true
    isUserInteractionEnabled = false
    let color = MemoryPictures.color(photo)
    tone.colors = [UIColor.tone(of: color, 0.42).cgColor, UIColor.tone(of: color, 0.2).cgColor]
    shade.colors = [UIColor(white: 0, alpha: 0.45).cgColor, UIColor.clear.cgColor, UIColor.clear.cgColor, UIColor(white: 0, alpha: 0.6).cgColor]
    shade.locations = [0, 0.2, 0.66, 1]
    picture.contentsGravity = .resizeAspectFill
    picture.masksToBounds = true
    drifter.anchorPoint = anchor
    drifter.addSublayer(picture)
    for part in [tone, drifter, shade] { layer.addSublayer(part) }
    show(pictures.peek(photo, .screen), softly: false)
  }

  required init?(coder: NSCoder) { nil }

  deinit {
    load?.cancel()
    starting?.cancel()
  }

  private func show(_ image: CGImage?, softly: Bool) {
    guard let image else { return }
    if ratio == 0 { ratio = Double(image.width) / Double(max(1, image.height)) }
    if softly { picture.add(LayerMotion.dissolve(Motion.quick), forKey: "in") }
    self.image = image
    picture.contents = image
    setNeedsLayout()
  }

  /// `slide`: the one it is on, and its frame when nothing shares it. `screen`: what that is laid out in when it has grown.
  func place(_ frame: CGRect, on slide: CGRect, screen: CGSize) {
    let slide = slide.offsetBy(dx: -frame.minX, dy: -frame.minY)
    let isSame = bounds.size == frame.size && self.slide == slide && self.screen == screen
    self.slide = slide
    self.screen = screen
    CATransaction.begin()
    CATransaction.setDisableActions(true)
    self.frame = frame
    if !isSame { arrange() }
    CATransaction.commit()
  }

  override func layoutSubviews() {
    super.layoutSubviews()
    CATransaction.begin()
    CATransaction.setDisableActions(true)
    arrange()
    CATransaction.commit()
  }

  private func arrange() {
    tone.frame = bounds
    // One shade for the whole slide, of which each photo has its part.
    shade.frame = slide
    drifter.bounds.size = bounds.size
    drifter.position = CGPoint(x: bounds.width * anchor.x, y: bounds.height * anchor.y)
    guard ratio > 0, bounds.height > 0 else { return }
    let size = isShared ? MemoryStage.cover(ratio, in: bounds.size) : MemoryStage.picture(ratio, in: bounds.size, screen: screen)
    let frame = CGRect(x: (bounds.width - size.width) / 2, y: (bounds.height - size.height) / 2, width: size.width, height: size.height)
    picture.frame = frame
    player?.layer.frame = frame
  }

  // MARK: Pictures

  func loadPicture(side: Int) {
    if load != nil || isPictureDone && image != nil { return }
    if pictures.has(photo, .screen) {
      show(pictures.peek(photo, .screen), softly: false)
      return settle()
    }
    load = Task { [weak self, pictures, photo] in
      let found = await pictures.get(photo, .screen, side: side)
      guard let self, !Task.isCancelled else { return }
      load = nil
      if let found, found !== image { show(found, softly: image != nil) }
      settle()
    }
  }

  private func settle() {
    isPictureDone = true
    onChange()
  }

  /// Not kept in the background.
  func dropPicture() {
    load?.cancel()
    load = nil
    isPictureDone = false
    image = nil
    picture.contents = pictures.peek(photo, .screen)
  }

  // MARK: Being up

  func set(up: Bool, reduced: Bool) {
    if isUp == up { return }
    isUp = up
    if up {
      // A video's poster drifting under it, while the video did not, showed the picture twice, out of step.
      if !isVideo, !isShared { drift(reduced) }
    } else {
      stop()
    }
  }

  private func drift(_ reduced: Bool) {
    if reduced { return }
    let from = drifter.presentation()?.transform ?? drifter.transform
    isDrifted.toggle()
    let scale = isDrifted ? MemoryShape.drift : 1
    CATransaction.begin()
    CATransaction.setDisableActions(true)
    drifter.transform = CATransform3DMakeScale(scale, scale, 1)
    CATransaction.commit()
    drifter.add(LayerMotion.drift(from: from, to: drifter.transform), forKey: "drift")
  }

  // MARK: Video. It plays whatever the user chose about playing by itself: that is about the viewer.

  func play(_ plays: Bool) {
    guard isVideo, isUp else { return }
    if let player {
      plays ? player.play() : player.pause()
      return
    }
    guard plays, starting == nil, !hasNoVideo else { return }
    starting = Task { [weak self, video, photo] in
      let found = await video(photo)
      guard let self, !Task.isCancelled else { return }
      starting = nil
      guard isUp else { return }
      guard let found else { return fail() }
      let clip = MemoryClip(found)
      clip.onPlaying = { [weak self] in self?.began() }
      clip.onFailed = { [weak self] in self?.fail() }
      player = clip
      layer.insertSublayer(clip.layer, above: drifter)
      arrange()
      clip.play()
    }
  }

  private func began() {
    // Over its poster, once there is something to see: it fades in, as the poster faded in.
    if let clip = player?.layer {
      CATransaction.begin()
      CATransaction.setDisableActions(true)
      clip.opacity = 1
      CATransaction.commit()
      clip.add(LayerMotion.fade(from: 0, Motion.quick), forKey: "in")
    }
    isPlaying = true
    onChange()
  }

  private func fail() {
    stop()
    hasNoVideo = true
    onChange()
  }

  private func stop() {
    isPlaying = false
    starting?.cancel()
    starting = nil
    player?.close()
    player?.layer.removeFromSuperlayer()
    player = nil
  }
}

/// Plays without sound: nobody asked for one, and it would stop somebody's music.
@MainActor
final class MemoryClip {
  let layer = AVPlayerLayer()
  var onPlaying: () -> Void = {}
  var onFailed: () -> Void = {}
  private let player = AVPlayer()
  private let video: MemoryVideo
  private var watches: [NSKeyValueObservation] = []

  init(_ video: MemoryVideo) {
    self.video = video
    let item = AVPlayerItem(asset: video.asset)
    player.isMuted = true
    player.actionAtItemEnd = .pause
    player.allowsExternalPlayback = false
    layer.player = player
    layer.videoGravity = .resizeAspectFill
    layer.masksToBounds = true
    layer.opacity = 0
    watches = [
      item.observe(\.status) { [weak self] item, _ in
        if item.status == .failed { Task { @MainActor in self?.onFailed() } }
      },
      layer.observe(\.isReadyForDisplay) { [weak self] layer, _ in
        if layer.isReadyForDisplay { Task { @MainActor in self?.onPlaying() } }
      },
    ]
    player.replaceCurrentItem(with: item)
  }

  func play() { player.play() }
  func pause() { player.pause() }

  func close() {
    watches.forEach { $0.invalidate() }
    watches = []
    player.pause()
    player.replaceCurrentItem(with: nil)
    layer.player = nil
  }
}
#endif
