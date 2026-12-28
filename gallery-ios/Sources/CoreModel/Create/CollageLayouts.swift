import Foundation

/// Layouts beyond the grids, the same as the web's `collage-layouts.ts`. Each fills a room of the page's units and keeps half a gap
/// inside its edges and around every photo, so the space between two photos is the space around the page.
extension Collage {
  /// The room without the half gap around it.
  private static func inner(_ room: Size, _ gap: Double) -> Box {
    Box(x: gap / 2, y: gap / 2, width: room.width - gap, height: room.height - gap)
  }

  private static func inset(_ box: Box, _ gap: Double) -> Frame {
    Frame(box: Box(x: box.x + gap / 2, y: box.y + gap / 2, width: box.width - gap, height: box.height - gap))
  }

  private static func bounds(of points: [Point]) -> Box {
    let xs = points.map(\.x), ys = points.map(\.y)
    let left = xs.min() ?? 0, top = ys.min() ?? 0
    return Box(x: left, y: top, width: (xs.max() ?? 0) - left, height: (ys.max() ?? 0) - top)
  }

  private static let slope = 0.16

  /// Photos beside each other on a wide page and under each other on a high one, cut apart by leaning lines.
  static func slanted(_ count: Int, _ room: Size, _ gap: Double) -> [Frame] {
    let box = inner(room, gap), isHigh = box.height > box.width
    let length = isHigh ? box.height : box.width, across = isHigh ? box.width : box.height
    let second = (count + 1) / 2
    let bands = count < 4 ? [count] : [count - second, second]
    let depth = across / Double(bands.count)
    return bands.enumerated().flatMap { band, inBand in
      let step = length / Double(inBand)
      // The next band leans the other way.
      let lean = min((slope * depth) / 2, step * 0.2) * (band % 2 == 1 ? -1 : 1)
      let beside = (gap / 2) * hypot(1, (2 * lean) / depth)
      let near = Double(band) * depth + gap / 2, far = Double(band + 1) * depth - gap / 2
      // Where a line that crosses the middle of the band at `middle` is, that far across.
      func at(_ middle: Double, _ across: Double) -> Double { middle + lean * (1 - (2 * (across - Double(band) * depth)) / depth) }
      return (0..<inBand).map { index in
        func start(_ across: Double) -> Double { index == 0 ? gap / 2 : at(Double(index) * step, across) + beside }
        func end(_ across: Double) -> Double { index == inBand - 1 ? length - gap / 2 : at(Double(index + 1) * step, across) - beside }
        let outline = [(start(near), near), (end(near), near), (end(far), far), (start(far), far)].map { along, across in
          isHigh ? Point(x: box.x + across, y: box.y + along) : Point(x: box.x + along, y: box.y + across)
        }
        return Frame(box: bounds(of: outline), isSquare: true, outline: outline)
      }
    }
  }

  /// A round photo over the others: in their middle, or in a corner when there is only one other.
  static func centerpiece(_ others: [Frame], _ room: Size, _ gap: Double) -> [Frame] {
    let side = min(room.width, room.height) * 0.46
    let place = others.count > 1 ? Point(x: 0.5, y: 0.5) : Point(x: 0.9, y: 0.92)
    let box = Box(x: (room.width - side) * place.x, y: (room.height - side) * place.y, width: side, height: side)
    return others + [Frame(box: box, isRound: true, rim: max(10, gap))]
  }

  /// Columns that start at different heights.
  static func steps(_ count: Int, _ room: Size, _ gap: Double) -> [Frame] {
    let box = inner(room, gap)
    let columns = box.width > box.height ? min(count, 3) : count < 5 ? 2 : 3
    let drop = box.height * 0.1, width = box.width / Double(columns)
    return (0..<columns).flatMap { column in
      let inColumn = (count - column + columns - 1) / columns
      let height = (box.height - drop) / Double(inColumn)
      return (0..<inColumn).map { row in
        inset(
          Box(
            x: box.x + Double(column) * width, y: box.y + (column % 2 == 1 ? drop : 0) + Double(row) * height, width: width, height: height),
          gap)
      }
    }
  }

  /// One large photo, with the others in a strip under it, or beside it on a wide page where they fit.
  static func bigAndStrip(_ count: Int, _ room: Size, _ gap: Double) -> [Frame] {
    let box = inner(room, gap), isWide = box.width > box.height && count < 5
    let big = isWide ? 0.7 : 0.74, small = 1 / Double(count - 1)
    let parts = [Box(x: 0, y: 0, width: 1, height: big)]
      + (0..<(count - 1)).map { Box(x: Double($0) * small, y: big, width: small, height: 1 - big) }
    return parts.map { part in
      let part = isWide ? Box(x: part.y, y: part.x, width: part.height, height: part.width) : part
      return inset(
        Box(
          x: box.x + part.x * box.width, y: box.y + part.y * box.height, width: part.width * box.width, height: part.height * box.height),
        gap)
    }
  }

  /// By number of photos: middle and radius of each circle, on a page 1 wide and 1.16 high.
  private static func circles(_ count: Int) -> [[Double]] {
    switch count {
    case 2: [[0.33, 0.36, 0.31], [0.71, 0.86, 0.27]]
    case 3: [[0.31, 0.32, 0.29], [0.76, 0.64, 0.22], [0.31, 0.88, 0.25]]
    case 4: [[0.29, 0.31, 0.27], [0.77, 0.27, 0.2], [0.23, 0.82, 0.2], [0.71, 0.81, 0.27]]
    case 5: [[0.27, 0.28, 0.25], [0.76, 0.24, 0.21], [0.62, 0.62, 0.17], [0.23, 0.79, 0.21], [0.73, 0.97, 0.17]]
    case 6: [[0.25, 0.25, 0.23], [0.7, 0.21, 0.18], [0.79, 0.61, 0.19], [0.36, 0.67, 0.18], [0.18, 1, 0.14], [0.68, 0.97, 0.17]]
    default: []
    }
  }

  /// Circles of different sizes.
  static func bubbles(_ count: Int, _ room: Size, _ gap: Double) -> [Frame] {
    let isWide = room.width > room.height
    let width = isWide ? room.height : room.width, height = isWide ? room.width : room.height
    let scale = min(width, height / 1.16)
    return circles(count).map { circle in
      let (x, y, radius) = (circle[0], circle[1], circle[2])
      // Longer pages spread them out, each as far from the edges as before in proportion.
      let middle = Point(
        x: scale * radius + ((x - radius) / (1 - 2 * radius)) * (width - 2 * scale * radius),
        y: scale * radius + ((y - radius) / (1.16 - 2 * radius)) * (height - 2 * scale * radius))
      let half = scale * radius - gap / 2
      let (left, top) = isWide ? (middle.y, middle.x) : (middle.x, middle.y)
      return Frame(box: Box(x: left - half, y: top - half, width: 2 * half, height: 2 * half), isRound: true)
    }
  }
}
