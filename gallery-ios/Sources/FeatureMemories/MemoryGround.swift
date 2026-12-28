#if canImport(UIKit)
import CoreAPI
import UIKit
import UIMotion

/// What is around a photo: a blurred copy of it, on its own color.
final class MemoryGround: UIView {
  private let tone = CAGradientLayer(), blur = CALayer()

  init(_ photo: MemoryPhoto, _ pictures: MemoryPictures) {
    super.init(frame: .zero)
    clipsToBounds = true
    isUserInteractionEnabled = false
    let color = MemoryPictures.color(photo)
    tone.colors = [UIColor.tone(of: color, 0.42).cgColor, UIColor.tone(of: color, 0.2).cgColor]
    blur.contents = pictures.blur(photo)
    blur.contentsGravity = .resizeAspectFill
    blur.masksToBounds = true
    blur.opacity = Float(MemoryShape.blur)
    layer.addSublayer(tone)
    layer.addSublayer(blur)
  }

  required init?(coder: NSCoder) { nil }

  override func layoutSubviews() {
    super.layoutSubviews()
    CATransaction.begin()
    CATransaction.setDisableActions(true)
    tone.frame = bounds
    blur.frame = bounds
    CATransaction.commit()
  }
}
#endif
