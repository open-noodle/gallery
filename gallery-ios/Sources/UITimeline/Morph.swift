#if canImport(UIKit)
import CoreModel
import GalleryImages
import QuartzCore
import UIKit

/// Between three photos a row and one photo a row at its own shape, as the system's Photos does it: the three-a-row grid
/// grows around the pinched photo, and every row stretches by the same amount, the side columns as much as the middle,
/// until the pinched photo stands at its own shape at the nearest level's size. The edges stretch and the pictures fill
/// them, so each square's crop opens out; nothing fades over the pinched photo. Only at the very end do the rows above and
/// below give way to the nearest level's own, which lies underneath.
final class MorphLayer: Still {
  private var tiles: [Int: Tile] = [:]
  private var pool: [Tile] = []

  /// The share of the way, at the nearest end, in which the rows around the pinched photo give way to the nearest level's.
  static let handOver = 0.3

  /// `f`: 0 at the nearest level, 1 at three a row. `far` is the three-a-row level and `pf` where it stands now;
  /// `near` the nearest level, for the pinched photo's shape.
  @MainActor func show(
    _ view: GridView, near: GridLayout, far: GridLayout, _ pf: Pinch.Placed, f: Double, around anchor: Int, height: Double, width: Double
  ) {
    let t = 1 - f, e = t * t * (3 - 2 * t)
    let shape = near.cellHeight(anchor) / near.cell
    let k = 1 + (shape - 1) * e, s = pf.scale
    let w = far.cell * s, h = far.cell * s * k
    // The pinched photo's center stays where the pinch keeps it.
    let center = pf.y + (far.top(anchor) + far.cell / 2) * s
    let rowsUp = Int((center / (far.pitch * s * k)).rounded(.up)) + 1
    let rowsDown = Int(((height - center) / (far.pitch * s * k)).rounded(.up)) + 1
    let lo = max(0, anchor - rowsUp * far.cols - far.cols), hi = min(far.index.size - 1, anchor + rowsDown * far.cols + far.cols)
    let around = min(1, f / MorphLayer.handOver)
    let tier = ThumbTier(rawValue: Density.tier(w, Double(view.look.scale))) ?? .high
    var keep = Set<Int>()
    if lo <= hi {
      for i in lo...hi {
        let frame = CGRect(
          x: pf.x + far.left(i) * s, y: center - h / 2 + (far.top(i) - far.top(anchor)) * s * k, width: w, height: h)
        guard frame.maxY > -20, frame.minY < height + 20, frame.maxX > -20, frame.minX < width + 20 else { continue }
        keep.insert(i)
        let tile: Tile
        if let had = tiles[i] {
          tile = had
          if !tile.complete { tile.show(view.thumbs, instant: true) }
        } else {
          tile = pool.popLast() ?? Tile()
          tile.begin(i, far.index, frame.width, CGFloat(Density.radius(far.cell)), tier, height: frame.height, whole: true)
          tile.anchorPoint = .zero
          tile.show(view.thumbs, instant: true)
          if !tile.complete { view.thumbs.request(tile.key, tier) }
          let key = tile.key, covers = view.thumbs.covers
          if let whole = covers.peek(key, .large) {
            tile.showWhole(whole, key, instant: true)
          } else {
            Task { @MainActor [weak tile] in if let whole = await covers.load(key, .large) { tile?.showWhole(whole, key, instant: true) } }
          }
          addSublayer(tile)
          tiles[i] = tile
        }
        tile.place(frame)
        tile.opacity = i == anchor ? 1 : Float(around)
      }
    }
    for (i, tile) in tiles where !keep.contains(i) {
      tile.removeFromSuperlayer()
      pool.append(tile)
      tiles[i] = nil
    }
  }

  func clear() {
    for t in tiles.values {
      t.removeFromSuperlayer()
      pool.append(t)
    }
    tiles = [:]
  }
}
#endif
