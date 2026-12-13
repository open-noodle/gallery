#if canImport(UIKit)
@preconcurrency import AVFoundation
import CoreAPI
import CoreImage
import UIKit

/// One slide: the photo as the look wants it, a blurred copy behind it, or a video. Also the television's whole screen.
final class SlideView: UIView {
  private let backdrop = UIImageView()
  private let dim = UIView()
  private let zoomer = UIView()
  private let photo = UIImageView()
  private let video = PlayerView()
  private let spinner = UIActivityIndicatorView(style: .large)
  private(set) var image: CGImage?
  private var look = SlideshowLook.blurred
  private var blurTask: Task<Void, Never>?

  override init(frame: CGRect) {
    super.init(frame: frame)
    backgroundColor = .black
    clipsToBounds = true
    backdrop.contentMode = .scaleAspectFill
    dim.backgroundColor = UIColor.black.withAlphaComponent(0.2)
    photo.contentMode = .scaleAspectFit
    video.isHidden = true
    spinner.color = .white
    spinner.hidesWhenStopped = true
    zoomer.addSubview(photo)
    zoomer.addSubview(video)
    for v in [backdrop, dim, zoomer, spinner] { addSubview(v) }
    isAccessibilityElement = true
    accessibilityTraits = .image
  }

  required init?(coder: NSCoder) { nil }

  override func layoutSubviews() {
    super.layoutSubviews()
    let t = zoomer.transform
    zoomer.transform = .identity
    for v in [backdrop, dim, zoomer] { v.frame = bounds }
    photo.frame = zoomer.bounds
    video.frame = zoomer.bounds
    zoomer.transform = t
    spinner.center = CGPoint(x: bounds.midX, y: bounds.midY)
  }

  var isLoading: Bool {
    get { spinner.isAnimating }
    set { newValue ? spinner.startAnimating() : spinner.stopAnimating() }
  }

  func set(_ look: SlideshowLook) {
    self.look = look
    photo.contentMode = look == .cover ? .scaleAspectFill : .scaleAspectFit
    video.player.videoGravity = look == .cover ? .resizeAspectFill : .resizeAspect
    backdrop.isHidden = look != .blurred
    dim.isHidden = look != .blurred
    if look == .blurred, backdrop.image == nil, let image { blur(image) }
  }

  func show(_ image: CGImage) {
    self.image = image
    photo.image = UIImage(cgImage: image)
    isLoading = false
    if look == .blurred { blur(image) }
  }

  /// Played over its first picture, which stays until the video has a frame.
  func attach(_ player: AVPlayer?) {
    video.player.player = player
    video.isHidden = player == nil
  }

  var player: AVPlayer? { video.player.player }

  /// 1 is the whole photo in its place.
  func zoom(_ scale: Double) {
    let s = CGFloat(scale)
    if zoomer.transform.a != s { zoomer.transform = CGAffineTransform(scaleX: s, y: s) }
  }

  /// A copy of a few dozen pixels, blurred and stretched: what is behind a photo that does not fill the screen
  /// (Flutter: a blur of 30 over the photo, darkened by a fifth).
  private func blur(_ image: CGImage) {
    blurTask?.cancel()
    let box = ImageBox(image)
    blurTask = Task { [weak self] in
      let made = await Task.detached(priority: .utility) { SlideView.blurred(box) }.value
      guard let self, !Task.isCancelled, self.image === image, let made else { return }
      backdrop.image = UIImage(cgImage: made.image)
    }
  }

  // A CIContext may be used from any thread.
  private nonisolated(unsafe) static let context = CIContext(options: [.useSoftwareRenderer: false])

  nonisolated static func blurred(_ box: ImageBox) -> ImageBox? {
    let input = CIImage(cgImage: box.image)
    let side = max(input.extent.width, input.extent.height)
    guard side > 0 else { return nil }
    let small = input.transformed(by: CGAffineTransform(scaleX: 64 / side, y: 64 / side))
    let soft = small.clampedToExtent().applyingGaussianBlur(sigma: 3).cropped(to: small.extent)
    return context.createCGImage(soft, from: small.extent).map(ImageBox.init)
  }
}

struct ImageBox: @unchecked Sendable {
  let image: CGImage
  init(_ image: CGImage) { self.image = image }
}

final class PlayerView: UIView {
  override static var layerClass: AnyClass { AVPlayerLayer.self }
  // The layer is the class above.
  var player: AVPlayerLayer { layer as? AVPlayerLayer ?? AVPlayerLayer() }
}
#endif
