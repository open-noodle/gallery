#if canImport(UIKit)
import CoreModel
import SwiftUI
import UIKit
import UIMotion

/// Photos lift and arc into a button. Above the page and its bars, below what is said about it.
@MainActor public final class Flights {
  public weak var overlay: UIView?
  /// Where buttons are in the window, by name.
  public var buttons: [String: CGPoint] = [:]
  /// For tests and recordings.
  public var policy = { MotionPolicy.grid }

  public init() {}

  /// Returns when the last one has landed, at once when there is nothing to move.
  public func fly(_ copies: [GridView.Copy], to button: String) async {
    guard let overlay, let to = buttons[button], !copies.isEmpty, !policy().reduced else { return }
    let end = overlay.convert(to, from: nil)
    await withCheckedContinuation { landed in
      CATransaction.begin()
      CATransaction.setCompletionBlock { landed.resume() }
      for (k, copy) in copies.enumerated() {
        let layer = CALayer()
        layer.frame = overlay.convert(copy.rect, from: nil)
        layer.contents = copy.image
        layer.contentsGravity = .resizeAspectFill
        layer.backgroundColor = UIColor(rgb: copy.color).cgColor
        layer.masksToBounds = true
        layer.cornerRadius = copy.corner
        overlay.layer.addSublayer(layer)
        let late = Double(k) * Motion.stagger
        layer.add(LayerMotion.send(from: layer.position, to: end, after: late), forKey: "fly")
        DispatchQueue.main.asyncAfter(deadline: .now() + Motion.send + late + 0.05) { layer.removeFromSuperlayer() }
      }
      CATransaction.commit()
    }
  }
}

extension GridView {
  /// Photos that were out of sight are shown again, with a fade and a pop: they came back.
  public func unveil(_ keys: Set<RowKey>) {
    veil(keys, false)
    if MotionPolicy.grid.reduced { return }
    for level in levels.values {
      for tile in level.tiles.values where keys.contains(tile.key) {
        tile.add(LayerMotion.fade(from: 0, Motion.base), forKey: "in")
        tile.add(Motion.snappy.layer("transform.scale", from: 0.8), forKey: "pop")
      }
    }
  }
}

/// Where flights are drawn. Over the whole window.
public struct FlightOverlay: UIViewRepresentable {
  private let flights: Flights
  public init(_ flights: Flights) { self.flights = flights }

  public func makeUIView(context _: Context) -> UIView {
    let view = UIView()
    view.isUserInteractionEnabled = false
    view.accessibilityElementsHidden = true
    flights.overlay = view
    return view
  }

  public func updateUIView(_: UIView, context _: Context) {}
}
#endif
