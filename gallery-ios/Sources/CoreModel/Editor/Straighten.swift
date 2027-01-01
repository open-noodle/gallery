import Foundation

/// Straightening by a few degrees (`web/src/lib/gallery/edit/straighten.ts`).
public enum Straighten {
  /// How far a photo is enlarged when it is turned, so that it still fills its own frame (`straighten_factors` in
  /// `native/crates/native_core/src/gallery.rs`, which draws the saved photo).
  public static func zoom(width: Double, height: Double, degrees: Double) -> Double {
    let angle = degrees * .pi / 180
    return cos(angle) + max(width / height, height / width) * abs(sin(angle))
  }

  /// Auto looks no further than this: what leans more is meant to, or needs a hand on the slider.
  private static let widest = 15
  private static let bins = 720
  /// How much better than usual the lines have to agree before they count as a horizon or a wall.
  private static let clear = 1.3

  private struct Edge {
    let x: Double, y: Double, weight: Double, isFlat: Bool
  }

  /// The edges that are nearly level or nearly upright: horizons, walls, door frames.
  private static func edges(_ rgba: [UInt8], _ width: Int, _ height: Int) -> [Edge] {
    let light = (0..<(width * height)).map { i in
      Float(0.2126 * Double(rgba[i * 4]) + 0.7152 * Double(rgba[i * 4 + 1]) + 0.0722 * Double(rgba[i * 4 + 2]))
    }
    var out: [Edge] = []
    guard width > 4, height > 4 else { return out }
    for y in 2..<(height - 2) {
      for x in 2..<(width - 2) {
        let i = y * width + x, above = i - width, below = i + width
        func at(_ place: Int) -> Double { Double(light[place]) }
        let right = at(below + 1) - at(below - 1), high = at(above + 1) - at(above - 1)
        let across = 2 * (at(i + 1) - at(i - 1)) + right + high
        let left = at(below + 1) - at(above + 1), other = at(below - 1) - at(above - 1)
        let down = 2 * (at(below) - at(above)) + left + other
        let strength = hypot(across, down)
        let isFlat = abs(down) > 2.5 * abs(across)
        if strength > 24, isFlat || abs(across) > 2.5 * abs(down) {
          out.append(Edge(
            x: Double(x) - Double(width) / 2, y: Double(y) - Double(height) / 2, weight: min(strength, 160), isFlat: isFlat))
        }
      }
    }
    return out
  }

  /// How well the edges line up along rows and columns once the photo is turned: high when a line falls into one row.
  private static func agreement(_ edges: [Edge], _ degrees: Double) -> Double {
    let angle = degrees * .pi / 180, c = cos(angle), s = sin(angle)
    var rows = [Float](repeating: 0, count: bins + 1), columns = rows
    func add(_ target: inout [Float], _ place: Double, _ weight: Double) {
      let bin = Int(place.rounded(.down)), part = place - Double(bin)
      guard bin >= 0, bin < bins else { return }
      target[bin] = Float(Double(target[bin]) + weight * (1 - part))
      target[bin + 1] = Float(Double(target[bin + 1]) + weight * part)
    }
    for e in edges {
      let place = Double(bins) / 2 + (e.isFlat ? e.y * c + e.x * s : e.x * c - e.y * s) * 1.4
      if e.isFlat { add(&rows, place, e.weight) } else { add(&columns, place, e.weight) }
    }
    return (0..<bins).reduce(0.0) { sum, i in
      let a = Double(rows[i]), b = Double(columns[i])
      return sum + (a * a + b * b)
    }
  }

  /// The degrees that make a photo's horizon or walls straight, or nil when nothing in it says which way is up. A sample
  /// 320 pixels long is enough, and what the web looks at.
  public static func find(rgba: [UInt8], width: Int, height: Int) -> Double? {
    let edges = edges(rgba, width, height)
    let tried = (0...(widest * 4)).map { index in
      let degrees = Double(index) / 2 - Double(widest)
      return (degrees: degrees, score: agreement(edges, degrees))
    }
    var best = tried[0]
    for each in tried where each.score > best.score { best = each }
    let usual = tried.map(\.score).sorted()[tried.count / 2]
    let middle = best.degrees
    for step in -4...4 {
      let degrees = middle + Double(step) / 10
      let score = agreement(edges, degrees)
      if score > best.score { best = (degrees, score) }
    }
    return usual > 0 && best.score / usual >= clear ? webRound(best.degrees * 10) / 10 : nil
  }
}
