import CoreModel
import Foundation

/// A face marked over a paused video at a moment (38.2): Flutter's rule for when it goes.
enum MomentMarkRule {
  /// The player moved away from the moment: a scrub, not the seek that placed it.
  static func hasLeft(position: Double, moment: Double) -> Bool { abs(position - moment) > 2 }
}

#if canImport(UIKit)
import Observation
import UIKit
import UIMotion

/// Video moments' part of the viewer (38.2), kept apart so the controller only gains these two calls.
extension ViewerController {
  /// Pauses the video in front at `time` (seconds of the player) with the face at `box` (fractions of the frame) marked, until it
  /// plays or moves away. Nothing happens for another video, or before the player is ready.
  public func showMoment(of video: RemoteId, at time: Double, box: CGRect) {
    guard let p = page, p.shown?.ref.remote == video, let s = session, s.isReady else { return }
    // The seek first: pausing sends it to the player at once.
    s.seek(to: time)
    s.pause()
    p.mark(box, at: time, of: s)
  }

  public func clearMoment(of video: RemoteId) {
    guard let p = page, p.shown?.ref.remote == video else { return }
    p.clearMark()
  }
}

extension PhotoPage {
  func mark(_ box: CGRect, at time: Double, of s: VideoSession) {
    clearMark()
    let m = MomentMark(box, at: time, of: s)
    m.frame = stage.bounds
    stage.addSubview(m)
    m.layer.add(LayerMotion.fade(from: 0, Motion.quick), forKey: "in")
  }

  func clearMark() {
    for case let m as MomentMark in stage.subviews { m.removeFromSuperview() }
  }
}

/// The rest of the picture dimmed and a white rounded box around the face, as on the web and in Flutter.
final class MomentMark: UIView {
  private let box: CGRect
  private let time: Double
  private weak var session: VideoSession?
  private let dim = CAShapeLayer(), ring = CAShapeLayer()

  init(_ box: CGRect, at time: Double, of session: VideoSession) {
    self.box = box
    self.time = time
    self.session = session
    super.init(frame: .zero)
    isUserInteractionEnabled = false
    isAccessibilityElement = false
    dim.fillRule = .evenOdd
    dim.fillColor = UIColor.black.withAlphaComponent(0.45).cgColor
    ring.fillColor = nil
    ring.strokeColor = UIColor.white.cgColor
    ring.lineWidth = 2
    layer.addSublayer(dim)
    layer.addSublayer(ring)
    watch()
  }

  required init?(coder: NSCoder) { nil }

  override func layoutSubviews() {
    super.layoutSubviews()
    let b = bounds
    let r = CGRect(x: b.width * box.minX, y: b.height * box.minY, width: b.width * box.width, height: b.height * box.height)
      .insetBy(dx: -4, dy: -4)
    let corner = min(12, min(r.width, r.height) / 4)
    let around = UIBezierPath(rect: b)
    around.append(UIBezierPath(roundedRect: r, cornerRadius: corner))
    CATransaction.begin()
    CATransaction.setDisableActions(true)
    dim.frame = b
    dim.path = around.cgPath
    ring.frame = b
    ring.path = UIBezierPath(roundedRect: r, cornerRadius: corner).cgPath
    CATransaction.commit()
  }

  /// Goes when the video plays, or the player is moved away from the moment.
  private func watch() {
    guard let s = session else { return removeFromSuperview() }
    if s.plays || MomentMarkRule.hasLeft(position: s.position, moment: time) { return removeFromSuperview() }
    withObservationTracking {
      _ = s.status
      _ = s.position
    } onChange: { [weak self] in
      DispatchQueue.main.async { MainActor.assumeIsolated { self?.watch() } }
    }
  }
}
#endif
