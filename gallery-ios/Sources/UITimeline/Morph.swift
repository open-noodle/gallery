#if canImport(UIKit)
import CoreModel
import GalleryImages
import QuartzCore
import UIKit

/// Between three photos a row and one photo a row at its own shape, as the system's Photos does it: the three-a-row grid
/// grows around the pinched photo, and every row stretches by the same amount, the side columns as much as the middle,
/// until the pinched photo stands at its own shape at the nearest level's size. The edges stretch and the pictures fill
/// them, so each square's crop opens out; nothing fades over the pinched photo. At the very end the photos above and below
/// it give way to the nearest level's own, each inside the frame it has (`MorphRows`).
final class MorphLayer: Still {
  /// The three-a-row grid's photos, and those that come in the pinched photo's column.
  private var tiles: [Int: Tile] = [:], coming: [Int: Tile] = [:]
  private var pool: [Tile] = []

  /// `edge` is where the photos begin: nothing of them reaches over what is above.
  @MainActor func show(_ view: GridView, _ m: MorphRows, _ far: GridLayout, edge: Double, height: Double, width: Double) {
    let top = max(0, edge)
    masksToBounds = true
    bounds = CGRect(x: 0, y: top, width: width, height: max(0, height - top))
    position = CGPoint(x: 0, y: top)
    var keep = Set<Int>(), keepComing = Set<Int>()
    for row in m.rows {
      for (c, i) in row.photos.enumerated() {
        let frame = CGRect(x: m.left + Double(c - m.middle) * m.step, y: row.top, width: m.width, height: row.tall)
        guard frame.maxX > -20, frame.minX < width + 20 else { continue }
        let comes = c == m.middle && row.comes != i ? row.comes : nil
        if let i {
          keep.insert(i)
          let t = tiles[i] ?? tile(view, i, far, frame)
          tiles[i] = t
          t.place(frame)
          // Under a photo that comes it stays whole, so nothing is seen through the two; where none comes it goes by itself.
          let goes = c == m.middle && row.comes != i
          t.opacity = !goes ? 1 : comes == nil ? Float(1 - m.fade) : m.fade < 1 ? 1 : 0
          if !t.complete { t.show(view.thumbs, instant: true) }
        }
        if let comes, m.fade > 0 {
          keepComing.insert(comes)
          let t = coming[comes] ?? tile(view, comes, far, frame)
          if coming[comes] == nil {
            coming[comes] = t
            t.zPosition = 1
            if view.badges { t.badge(far.index.tile(comes), view.details?.detail(t.key), view.badgeRules, view.look.scale) }
          }
          t.place(frame)
          t.opacity = Float(m.fade)
          if !t.complete { t.show(view.thumbs, instant: true) }
        }
      }
    }
    drop(&tiles, but: keep)
    drop(&coming, but: keepComing)
  }

  @MainActor private func tile(_ view: GridView, _ i: Int, _ far: GridLayout, _ frame: CGRect) -> Tile {
    let tile = pool.popLast() ?? Tile()
    let tier = ThumbTier(rawValue: Density.tier(frame.width, Double(view.look.scale))) ?? .high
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
    return tile
  }

  private func drop(_ from: inout [Int: Tile], but keep: Set<Int>) {
    for (i, tile) in from where !keep.contains(i) {
      tile.removeFromSuperlayer()
      pool.append(tile)
      from[i] = nil
    }
  }

  func clear() {
    drop(&tiles, but: [])
    drop(&coming, but: [])
  }
}
#endif
