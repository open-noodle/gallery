import Foundation

/// The geometry of a collage, the same as the web's (`web/src/lib/gallery/create/collage.ts`) and the Android app's: all
/// three replay `gallery-android/fixtures/collage`. A page is `pageWidth` units wide whatever its size in pixels, so the
/// preview and the saved photo are one drawing at two scales. Design: `specs/2026-12-23-create-design.md`.
public enum Collage {
  public static let pageWidth = 1000.0
  public static let minPhotos = 2
  public static let maxPhotos = 6
  public static let maxZoom = 4.0

  /// The pages' shapes: width by height.
  public static let shapes: [(label: String, ratio: Double)] = [("4:5", 4.0 / 5), ("1:1", 1), ("9:16", 9.0 / 16), ("3:2", 3.0 / 2)]
  public static let backgrounds: [UInt32] = [0xFFFFFF, 0xF3EAD9, 0x18191C, 0xF6C9C4, 0xBCD7E6, 0xC9D8BD]
  static let titleHeight = 110.0

  public struct Size: Hashable, Sendable {
    public var width, height: Double
    public init(_ width: Double, _ height: Double) { (self.width, self.height) = (width, height) }
  }

  public struct Box: Hashable, Sendable {
    public var x, y, width, height: Double
    public init(x: Double, y: Double, width: Double, height: Double) {
      (self.x, self.y, self.width, self.height) = (x, y, width, height)
    }
    public var size: Size { Size(width, height) }
  }

  /// White paper around a photo, as on a print; `bottom` is the wider edge, and can reach under other frames.
  public struct Paper: Hashable, Sendable {
    public var edge, bottom: Double
  }

  public struct Frame: Hashable, Sendable {
    public var box: Box
    /// Degrees, clockwise.
    public var turn = 0.0
    public var isRound = false
    /// Its corners stay square whatever the page's setting.
    public var isSquare = false
    public var paper: Paper?

    public init(box: Box, turn: Double = 0, isRound: Bool = false, isSquare: Bool = false, paper: Paper? = nil) {
      (self.box, self.turn, self.isRound, self.isSquare, self.paper) = (box, turn, isRound, isSquare, paper)
    }
  }

  /// The part of a photo a frame shows: the point it centers on, in parts of the photo, and how far it is zoomed in.
  public struct View: Hashable, Sendable {
    public var x, y, zoom: Double
    public init(x: Double, y: Double, zoom: Double) { (self.x, self.y, self.zoom) = (x, y, zoom) }
    /// Photos are seldom centered on what matters: heads are nearer the top.
    public static let start = View(x: 0.5, y: 0.42, zoom: 1)
  }

  public struct Page: Hashable, Sendable {
    public var ratio, gap: Double
    public var hasTitle: Bool
    public init(ratio: Double, gap: Double, hasTitle: Bool) { (self.ratio, self.gap, self.hasTitle) = (ratio, gap, hasTitle) }

    public var height: Double { pageWidth / ratio }
    /// Where the title goes: a band at the bottom of the page.
    public var titleBox: Box { Box(x: 40, y: height - titleHeight, width: pageWidth - 80, height: titleHeight - 20) }
    var room: Size { Size(pageWidth, height - (hasTitle ? titleHeight : 0)) }
  }

  public enum Layout: String, CaseIterable, Sendable {
    case grid1 = "grid-1"
    case grid2 = "grid-2"
    case grid3 = "grid-3"
    case prints, booth, portholes
  }

  public static func frames(_ layout: Layout, count: Int, page: Page) -> [Frame] {
    switch layout {
    case .grid1: grid(0, count, page)
    case .grid2: grid(1, count, page)
    case .grid3: grid(2, count, page)
    case .prints: prints(count, page)
    case .booth: booth(count, page)
    case .portholes: portholes(count, page)
    }
  }

  // MARK: Layouts

  /// The gap is the same between photos and around the page.
  private static func grid(_ index: Int, _ count: Int, _ page: Page) -> [Frame] {
    let gap = page.gap, room = page.room
    return CollageGrids.parts(count, index).map { part in
      Frame(
        box: Box(
          x: gap / 2 + part[0] * (room.width - gap) + gap / 2, y: gap / 2 + part[1] * (room.height - gap) + gap / 2,
          width: part[2] * (room.width - gap) - gap, height: part[3] * (room.height - gap) - gap
        ))
    }
  }

  /// Rows and columns that leave the largest cells for things about as wide as they are high, kept close together.
  private static func cells(_ count: Int, _ room: Size) -> [Box] {
    var columns = 1, side = 0.0
    for tried in 1...count {
      let found = min(room.width / Double(tried), room.height / Double((count + tried - 1) / tried))
      // Nearly as large in fewer rows fills a wide page better.
      if found * 1.12 > side { (columns, side) = (tried, found) }
    }
    let rows = (count + columns - 1) / columns
    let width = min(room.width / Double(columns), side * 1.25), height = min(room.height / Double(rows), side * 1.25)
    let top = (room.height - Double(rows) * height) / 2
    return (0..<count).map { index in
      let row = index / columns
      // A last row that is not full is centered.
      let inRow = row == rows - 1 ? count - row * columns : columns
      let start = (room.width - Double(inRow) * width) / 2
      return Box(x: start + Double(index - row * columns) * width, y: top + Double(row) * height, width: width, height: height)
    }
  }

  private static func middle(of cell: Box, _ size: Size) -> Box {
    Box(
      x: cell.x + (cell.width - size.width) / 2, y: cell.y + (cell.height - size.height) / 2, width: size.width,
      height: size.height
    )
  }

  private static let turns: [Double] = [-5, 4, 3, -4, -3, 5]
  /// What a print turned by the largest of them takes up, in widths of the print.
  private static let turned = Size(1.12, 1.23)

  private static func prints(_ count: Int, _ page: Page) -> [Frame] {
    cells(count, page.room).enumerated().map { index, cell in
      let width = min(cell.width / turned.width, cell.height / turned.height) - page.gap
      let edge = width * 0.05
      let paper = Paper(edge: edge, bottom: width * 0.17)
      let outer = middle(of: cell, Size(width, width + paper.bottom - edge))
      return Frame(
        box: Box(x: outer.x + edge, y: outer.y + edge, width: width - 2 * edge, height: outer.height - edge - paper.bottom),
        turn: turns[index], isSquare: true, paper: paper
      )
    }
  }

  private static func portholes(_ count: Int, _ page: Page) -> [Frame] {
    cells(count, page.room).map { cell in
      let side = min(cell.width, cell.height) * 0.96 - page.gap
      return Frame(box: middle(of: cell, Size(side, side)), isRound: true)
    }
  }

  /// One strip of a photo booth, or two side by side when there are many photos or the page is wide.
  private static func booth(_ count: Int, _ page: Page) -> [Frame] {
    let room = page.room
    let strips = count > 3 || page.ratio > 1 ? 2 : 1
    let perStrip = (count + strips - 1) / strips
    let margin = 60.0
    let between = 12 + page.gap * 0.6
    let height = (room.height - 2 * margin - Double(perStrip - 1) * between) / Double(perStrip)
    let width = min(height * 1.3, (room.width - 2 * margin) / Double(strips) - 2 * between - 40)
    return (0..<count).map { index in
      let strip = index / perStrip
      let inStrip = strip == strips - 1 ? count - strip * perStrip : perStrip
      let top = (room.height - Double(inStrip) * height - Double(inStrip - 1) * between) / 2
      let center = room.width / 2 + (Double(strip) - Double(strips - 1) / 2) * (width + 2 * between + 40)
      let place = index - strip * perStrip
      return Frame(
        box: Box(x: center - width / 2, y: top + Double(place) * (height + between), width: width, height: height),
        isSquare: true,
        // The first photo of a strip brings the paper for all of it.
        paper: place == 0 ? Paper(edge: between, bottom: Double(inStrip - 1) * (height + between) + between) : nil
      )
    }
  }

  // MARK: Photos in their frames

  /// The part of a photo that fills a frame, in the photo's own pixels: never past its edges.
  public static func crop(_ photo: Size, in frame: Box, _ view: View) -> Box {
    let scale = max(frame.width / photo.width, frame.height / photo.height) * clamp(view.zoom, 1, maxZoom)
    let width = min(photo.width, frame.width / scale), height = min(photo.height, frame.height / scale)
    return Box(
      x: clamp(view.x * photo.width - width / 2, 0, photo.width - width),
      y: clamp(view.y * photo.height - height / 2, 0, photo.height - height), width: width, height: height
    )
  }

  /// The view after its photo is dragged by some units of the page, held where the photo's edge meets the frame's.
  public static func drag(_ photo: Size, in frame: Frame, _ view: View, by dx: Double, _ dy: Double) -> View {
    let crop = crop(photo, in: frame.box, view)
    let angle = (-frame.turn * Double.pi) / 180
    let alongX = dx * cos(angle) - dy * sin(angle), alongY = dx * sin(angle) + dy * cos(angle)
    let x = crop.x + crop.width / 2 - (alongX / frame.box.width) * crop.width
    let y = crop.y + crop.height / 2 - (alongY / frame.box.height) * crop.height
    return View(
      x: clamp(x, crop.width / 2, photo.width - crop.width / 2) / photo.width,
      y: clamp(y, crop.height / 2, photo.height - crop.height / 2) / photo.height, zoom: view.zoom
    )
  }

  private static func clamp(_ value: Double, _ low: Double, _ high: Double) -> Double { min(high, max(low, value)) }

  /// How much of a photo a frame cuts away: 0 when the shapes match, and the same for too wide as for too high.
  private static func cutAway(_ photo: Size, _ frame: Box) -> Double {
    abs(log(photo.width / photo.height / (frame.width / frame.height)))
  }

  /// Which photo goes in which frame so that least is cut away: up to 6 photos, so every order is tried.
  public static func arrange(_ photos: [Size], in frames: [Frame]) -> (order: [Int], cost: Double) {
    var best = (order: Array(photos.indices), cost: Double.infinity)
    func place(_ order: [Int], _ cost: Double) {
      if cost >= best.cost - 1e-9 { return }
      if order.count == frames.count {
        best = (order, cost)
        return
      }
      for index in photos.indices where !order.contains(index) {
        place(order + [index], cost + cutAway(photos[index], frames[order.count].box))
      }
    }
    place([], 0)
    return best
  }

  /// The grid that suits these photos best, with the photos in the order that suits it.
  public static func suggest(_ photos: [Size], page: Page) -> (layout: Layout, order: [Int]) {
    var best = (layout: Layout.grid1, order: Array(photos.indices)), cost = Double.infinity
    for layout in [Layout.grid1, .grid2, .grid3] {
      let found = arrange(photos, in: frames(layout, count: photos.count, page: page))
      if found.cost < cost - 1e-9 { (best, cost) = ((layout, found.order), found.cost) }
    }
    return best
  }
}
