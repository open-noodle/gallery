import CoreModel
import Foundation
import UIMotion

/// Two densities under the fingers: both scaled so the pinched photo has the same size and place in each, the nearer one
/// fading out over the other. The pinched photo goes from its column in one level to its column in the next as the fingers
/// go, so the grid zooms into the part of it the fingers are on and both edges line up when they let go: nothing has to
/// move after. Every level has an odd number of columns, so the middle stays the middle and nothing zigzags. Before a pinch
/// every unbroken density is made to start where it must for the pinched photo to keep its cells.
struct Pinch {
  /// The photo under the fingers, by key, and where it is in the snapshot shown now.
  private(set) var anchor: RowKey
  private(set) var position: Int
  /// Where its center stands on screen.
  let y: Double, fingerX: Double
  let topShowing: Bool
  /// The cell under the fingers at each density, counted from the left.
  private(set) var columns: [Int] = []

  init(anchor: RowKey, position: Int, y: Double, fingerX: Double, topShowing: Bool) {
    self.anchor = anchor
    self.position = position
    self.y = y
    self.fingerX = fingerX
    self.topShowing = topShowing
  }

  /// Where each density has to start. The settled one stays as it is.
  mutating func align(_ settled: Int, _ layout: (Int) -> GridLayout) -> [Int] {
    let g = layout(settled), v = g.visual(g.column(position))
    // Where across the grid the fingers are, 0 to 1: which block of columns the next level is.
    let across = (fingerX / (Double(g.cols) * g.pitch)).clamped(0, 1)
    columns = []
    var leads: [Int] = []
    for l in 0...Density.last {
      let o = layout(l)
      if l == settled {
        columns.append(v)
        leads.append(o.lead)
        continue
      }
      // Columns are odd at every level, so a nearer level is a block of this one's columns: the left, middle or right
      // three of five, as the fingers are on the left, the middle or the right. A further level has this one as such a
      // block. The pinched photo keeps its place in the block, so both edges meet the screen's when the fingers lift.
      let fewer = o.cols <= g.cols
      let start = Int((across * Double(abs(g.cols - o.cols))).rounded())
      let n = (fewer ? v - start : v + start).clamped(0, o.cols - 1)
      columns.append(n)
      // With the top of the list on screen, a first row that starts half-way would be seen: when the pinch starts, or when
      // this level brings it there, its rows being smaller (the grid straightened it once the fingers lifted, everything moving).
      let lead = topShowing || !o.flow ? 0 : Pinch.lead(o, o.visual(n) - position)
      // A level is drawn as small as the next one out before it gives way to it.
      let least = l < Density.last ? min(1, layout(l + 1).pitch / o.pitch) : 1
      leads.append(lead != 0 && Pinch.showsTop(o.starting(at: lead), position, y, least) ? 0 : lead)
    }
    return leads
  }

  private static func lead(_ g: GridLayout, _ n: Int) -> Int { (n % g.cols + g.cols) % g.cols }

  /// Whether any of the first row comes on screen with the photo at `position` held with its middle at `y`, the level drawn
  /// down to `least` of its size.
  static func showsTop(_ g: GridLayout, _ position: Int, _ y: Double, _ least: Double) -> Bool {
    y - least * (g.cellHeight(position) / 2 + g.top(position) - g.first - g.pitch) > 0
  }

  /// The list changed under the fingers. Every unbroken density starts where the anchor's cell is again the one it was in;
  /// the pages stay cut where they were.
  mutating func move(to index: TimelineIndex, from old: TimelineIndex, _ was: (Int) -> GridLayout) -> [Int] {
    let before = position
    let at = Place.survivor(of: Place.steady(position, old, index, Place.reach), old, index)
    position = at.position
    anchor = index.size > 0 ? index.key(at.position) : anchor
    return (0...Density.last).map { l in
      let g = was(l)
      return g.flow ? g.lead + before - at.position : 0
    }
  }

  // MARK: scale

  static func pitch(_ z: Double, _ pitches: [Double]) -> Double {
    let a = Int(z.rounded(.down)).clamped(0, Density.last), b = min(Density.last, a + 1), f = z - Double(a)
    return exp(log(pitches[a]) * (1 - f) + log(pitches[b]) * f)
  }

  static func zoom(_ pitch: Double, _ pitches: [Double]) -> Double {
    if pitch >= pitches[0] { return 0 }
    for a in 0..<Density.last {
      let pa = pitches[a], pb = pitches[a + 1]
      if pitch >= pb && pitch <= pa { return Double(a) + (pa == pb ? 0 : (log(pa) - log(pitch)) / (log(pa) - log(pb))) }
    }
    return Double(Density.last)
  }

  /// Where a pinch that ends here, this fast, settles.
  static func target(_ zoom: Double, _ speed: Double) -> Int {
    Int((zoom + speed * 0.12).rounded()).clamped(Int(zoom.rounded(.down)), Int(zoom.rounded(.up))).clamped(0, Density.last)
  }

  /// A change of scale per second as levels per second.
  static func speed(_ velocity: Double, _ zoom: Double, _ pitches: [Double]) -> Double {
    let a = Int(zoom.rounded(.down)).clamped(0, Density.last - 1)
    let slope = log(pitches[a]) - log(pitches[a + 1])
    let v = slope > 0 ? -velocity / slope : 0
    return v.isFinite ? v.clamped(-12, 12) : 0
  }

  /// Where the pinched photo's center stands across the screen at this zoom.
  private func center(_ zoom: Double, _ la: GridLayout, _ lb: GridLayout, _ pitch: Double) -> Double {
    let a = Int(zoom.rounded(.down)).clamped(0, Density.last), f = zoom - Double(a)
    let ca = Double(columns[a]) * la.pitch + la.cell / 2, cb = Double(columns[min(Density.last, a + 1)]) * lb.pitch + lb.cell / 2
    return ca + (cb - ca) * f
  }

  struct Placed: Equatable { var x, y, scale, shift: Double }

  /// Where the density drawn at `zoom` goes: screen = (x, y) + content * scale.
  func place(
    _ zoom: Double, _ g: GridLayout, _ level: Int, _ la: GridLayout, _ lb: GridLayout, _ pitch: Double, height: Double,
    foot: Double
  ) -> Placed {
    let a = Int(zoom.rounded(.down)).clamped(0, Density.last), f = zoom - Double(a)
    // Where the pinched photo's center goes. In its columns: where each level has it, from one to the next. Under the
    // fingers: where they hold it. Centers, not edges: the gaps are not the same share of a cell at each level.
    let cx = center(zoom, la, lb, pitch)
    let s = pitch / g.pitch
    // Neither end of the list comes away from the edge of the screen, so nothing has to snap back afterwards.
    let oy = y - (g.top(position) + g.cellHeight(position) / 2) * s
    let top = g.first * (1 - s)
    let shift = oy.clamped(min(top, height - foot * (1 - s) - g.height * s), top) - oy
    return Placed(x: cx - (Double(columns[level]) * g.pitch + g.cell / 2) * s, y: oy + shift, scale: s, shift: shift)
  }
}

/// The dissolve between two densities: it follows the fingers, but never faster than a fade, and not before the incoming
/// density has its pictures.
struct Dissolve {
  private(set) var pair = -1, blend = 0.0
  private var waited = 0.0

  mutating func begin(_ a: Int, _ f: Double) {
    if pair == a { return }
    pair = a
    blend = f > 0.5 ? 1 : 0
    waited = 0
  }

  mutating func end() { pair = -1 }

  mutating func step(_ f: Double, _ dt: Double, reduced: Bool, ready: (_ incoming: Bool) -> Bool) {
    let want = ((f - 0.18) / 0.64).clamped(0, 1)
    if blend == want {
      waited = 0
    } else if (blend > 0.02 && blend < 0.98) || waited > GridTimes.zoomWait || ready(want > blend) {
      let d = dt / (reduced ? GridTimes.zoomFadeReduced : GridTimes.zoomFade)
      blend = want > blend ? min(want, blend + d) : max(want, blend - d)
    } else {
      waited += dt
    }
  }

  /// How much of the nearer density covers the other.
  var opacity: Double { 1 - blend * blend * (3 - 2 * blend) }

  /// How much of a level can be seen, 0 to 1.
  func shown(_ l: Int) -> Double { pair < 0 ? 1 : l == pair ? 1 - blend : l == pair + 1 ? blend : 1 }
}
