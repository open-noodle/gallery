#if canImport(UIKit)
import CoreModel
import UIKit
import UIMotion

/// For the benchmark and the tests that drive the app: what is on screen as the layers have it, and moving it without a finger.
@_spi(Bench) extension GridView {
  public struct Spot {
    public let key: RowKey
    public let center: CGPoint
    /// Something better than a color is shown there.
    public let pictured: Bool
  }

  /// Instead of the system's setting.
  public static var motion: MotionPolicy? {
    get { MotionPolicy.gridOverride }
    set { MotionPolicy.gridOverride = newValue }
  }

  /// Photos on screen, in reading order, where their layers are.
  public func spots() -> [Spot] {
    // In a pinch the level on top, which the fingers hold.
    guard let l = zooming ? levels.max(by: { $0.value.zPosition < $1.value.zPosition })?.value : levels[settled] else {
      return []
    }
    return l.spots().filter { bounds.insetBy(dx: -1, dy: -1).contains($0.center) }
  }

  public var heldKey: RowKey? { zooming ? pinch?.anchor : lastHeld }
  public var sweeping: Bool { selection.sweeping }
  public var sweepNow: String { selection.about(index) }
  public var pageCount: Int { levels[settled]?.pages.count ?? 0 }
  /// Everything on screen is drawn as sharp as it gets.
  public var finished: Bool { levels[settled]?.finished ?? false }
  /// The very layers that show the photos on screen: the same ones after a change have not flickered.
  public func layerIds() -> Set<ObjectIdentifier> {
    guard let l = levels[settled] else { return [] }
    return Set(
      l.paged
        ? l.wantPages.compactMap { l.owner(of: $0).map { ObjectIdentifier($0) } } : l.tiles.values.map { ObjectIdentifier($0) })
  }

  public func begin(pinchAt p: CGPoint) { beginZoom(p) }
  public func pinch(by scale: Double) { pinchBy(scale) }
  public func endPinch() { settle(Int(zoom.rounded()), 0) }

  /// The scrubber as if a finger held it.
  public func hold(scrubber on: Bool, at f: Double = 0) { scrubber.force(on, at: f) }
}

@_spi(Bench) extension TimelineModel {
  /// The cards of Years or Months, moved as their scrubber moves them.
  public func scrub(cards f: Double) { cards?.scrub(to: f) }

  /// The scrubber of Years or Months as if a finger held it at `f`, and let go.
  public func hold(cards on: Bool, at f: Double = 0) { (cards as? CardOwner)?.view?.scrubber.force(on, at: f) }
}

extension LevelLayer {
  @MainActor func spots() -> [GridView.Spot] {
    let t = affineTransform()
    var out: [(Int, GridView.Spot)] = []
    if paged {
      for (first, l) in pages {
        guard let p = l.page else { continue }
        for n in p.keys.indices {
          let r = p.rect(n), s = CGFloat(p.scale)
          let c = CGPoint(x: l.position.x + r.midX / s, y: l.position.y + r.midY / s)
          out.append((first + n, GridView.Spot(key: p.keys[n], center: c.applying(t), pictured: l.hasPhoto || covered(c))))
        }
      }
    } else {
      for (k, l) in tiles where k % 4 == 0 {
        out.append(
          (l.index, GridView.Spot(key: l.key, center: l.position.applying(t), pictured: l.shownTier >= -1 || covered(l.position)))
        )
      }
    }
    return out.sorted { $0.0 < $1.0 }.map(\.1)
  }
}
#endif
