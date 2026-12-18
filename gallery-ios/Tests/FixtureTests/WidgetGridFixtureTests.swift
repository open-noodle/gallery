import CoreModel
import Foundation
import Testing

/// The widget grid's engine (#1425) as `widget_grid.json` says it answers, shared with the Android app: packing with bands,
/// editing, the two-column mapping, the size a stored one is drawn at, and the geometry.
struct WidgetGridFixtureTests {
  static let suite = Fixtures.suite("widget_grid")

  /// The fixture's widgets, from its `catalogue` dataset: a few letters, and `pin:` followed by any text.
  struct Cell: GridID {
    let rawValue: String
    let widget: GridWidget

    static let catalogue: [String: GridWidget] = {
      let json = WidgetGridFixtureTests.suite.datasets["catalogue"] as! [String: [String: Any]]
      return json.mapValues { w in
        let size = { (s: Any) in WidgetSize(rawValue: s as! String)! }
        return GridWidget(
          sizes: (w["sizes"] as! [Any]).map(size), defaultSize: size(w["default"]!),
          removal: w["removal"] as? String == "remove" ? .remove : .hide, bands: Set((w["bands"] as! [Any]).map(size)),
          name: "x", icon: "x")
      }
    }()

    init?(rawValue: String) {
      if let widget = Self.catalogue[rawValue], rawValue != "pin:" {
        self.widget = widget
      } else if rawValue.hasPrefix("pin:"), rawValue.count > 4, let widget = Self.catalogue["pin:"] {
        self.widget = widget
      } else {
        return nil
      }
      self.rawValue = rawValue
    }

    var grid: GridWidget { widget }
    static func == (a: Cell, b: Cell) -> Bool { a.rawValue == b.rawValue }
    func hash(into hasher: inout Hasher) { hasher.combine(rawValue) }
  }

  typealias Layout = WidgetGridLayout<Cell>
  private let all: (Cell) -> Bool = { _ in true }

  @Test func theSuiteIsTheOneThisRunnerKnows() {
    #expect(Self.suite.format == 1)
    #expect(Self.suite.cases.count == 27)
    #expect(Self.suite.cases.allSatisfy { $0.tags.isEmpty && !$0.steps.isEmpty })
  }

  @Test(arguments: suite.cases) func replay(_ c: Fixtures.Case) throws {
    for s in c.steps {
      let i = s.input, e = try #require(s.expected as? [String: Any])
      switch s.fn {
      case "pack":
        #expect(same(placed(Layout.pack(try entries(i["entries"]), columns: i["columns"] as! Int)), e["placed"]), "\(c.id)")
      case "layout":
        var layout = Layout(widgets: try stored(i["widgets"]), hidden: i["hidden"] as? [String] ?? [])
        let ops = try #require(i["ops"] as? [[String: Any]]), results = try #require(e["results"] as? [Any])
        #expect(ops.count == results.count)
        for (n, (op, expected)) in zip(ops, results).enumerated() {
          let got = try run(op, &layout)
          #expect(same(got, expected), "\(c.id) op \(n) \(op["op"]!): \(String(describing: got))")
        }
      case "drawnSize":
        let id = try #require(Cell(rawValue: i["id"] as! String))
        #expect(id.grid.drawnSize(i["stored"] as! String).rawValue == e["size"] as? String, "\(c.id)")
      case "spans":
        let columns = i["columns"] as! Int
        #expect(same(WidgetSize.allCases.map { s in s.span(columns: columns) }.map { "\($0.columns)x\($0.rows)" }, e["spans"]))
      case "rowTops":
        #expect(close(geometry(i).rowTops, e["tops"]), "\(c.id)")
      case "frames":
        let g = geometry(i)
        let frames = (i["items"] as! [String]).map(item).map { p in [g.origin(p).x, g.origin(p).y, g.size(p).x, g.size(p).y] }
        #expect(close(frames.flatMap { $0 }, (e["frames"] as? [[Any]])?.flatMap { $0 }), "\(c.id)")
      case "landedCentres":
        let heights = (i["bandHeights"] as? [String: Double] ?? [:]).reduce(into: [Cell: Double]()) { $0[Cell(rawValue: $1.key)!] = $1.value }
        let centres = geometry(i).landedCentres(try entries(i["entries"]), lifted: i["lifted"] as! Int, bandHeights: heights)
        #expect(close(centres.flatMap { [$0.x, $0.y] }, (e["centres"] as? [[Any]])?.flatMap { $0 }), "\(c.id)")
      case "geometry":
        let g = geometry(i), list = try entries(i["entries"])
        var values: [String: [Double]] = [:]
        for p in Layout.pack(list, columns: g.columns) {
          let o = g.origin(p), size = g.size(p), centre = g.centre(p)
          values["frame \(p.id.rawValue)"] = [o.x, o.y, size.x, size.y, centre.x, centre.y]
        }
        for lifted in i["lifted"] as! [Int] { values["landed \(lifted)"] = g.landedCentres(list, lifted: lifted).flatMap { [$0.x, $0.y] } }
        values["pitch"] = [g.pitchX, g.pitchY]
        let expected = try #require(e["values"] as? [String: Any])
        #expect(Set(values.keys) == Set(expected.keys), "\(c.id)")
        for (key, value) in values { #expect(close(value, expected[key]), "\(c.id) \(key)") }
      case "spacingTops":
        let tops = spacing(i).tops(heights: (i["heights"] as! [Any]).map { ($0 as! NSNumber).doubleValue }, isBand: i["isBand"] as! [Bool])
        #expect(close(tops, e["tops"]), "\(c.id)")
      case "spacingColumns":
        let g = spacing(i), width = (i["width"] as! NSNumber).doubleValue
        let cells = (i["cells"] as! [[Int]]).flatMap { [g.x(column: $0[0], of: $0[2], width: width), g.width(columns: $0[1], of: $0[2], width: width)] }
        #expect(close(cells, (e["cells"] as? [[Any]])?.flatMap { $0 }), "\(c.id)")
        #expect(close([g.bandX, g.bandWidth(width)], [e["bandX"]!, e["bandWidth"]!]), "\(c.id)")
      default: Issue.record("no runner for \(s.fn)")
      }
    }
  }

  /// `{cell, gap, bandGap, lead, inset}`.
  private func spacing(_ i: [String: Any]) -> GridSpacing {
    let o = i["spacing"] as! [String: Any]
    func n(_ key: String) -> Double { (o[key] as! NSNumber).doubleValue }
    return GridSpacing(cell: n("cell"), gap: n("gap"), bandGap: n("bandGap"), lead: n("lead"), inset: n("inset"))
  }

  private func run(_ op: [String: Any], _ layout: inout Layout) throws -> Any? {
    let columns = op["columns"] as? Int ?? 4
    func id() throws -> Cell { try #require(Cell(rawValue: op["id"] as! String)) }
    func size(_ key: String = "size") throws -> WidgetSize { try #require(WidgetSize(rawValue: op[key] as! String)) }
    switch op["op"] as! String {
    case "drawn": return layout.drawn(all).map { "\($0.id.rawValue):\($0.size.rawValue)" }
    case "ids": return layout.drawn(all).map(\.id.rawValue)
    case "stored": return layout.widgets.map { [$0.id, $0.size] }
    case "hidden": return layout.hidden
    case "hiddenIds": return layout.hiddenIds(all).map(\.rawValue)
    case "edited": return layout.isEdited
    case "packed": return placed(Layout.pack(layout.drawn(all), columns: columns))
    case "inPackedOrder": return layout.inPackedOrder(columns: columns, all).widgets.map(\.id)
    case "position": return try layout.position(of: id(), all).map { [$0.index, $0.count] }
    case "moveEarlier": return try layout.moveEarlier(id(), columns: columns, all)
    case "moveLater": return try layout.moveLater(id(), columns: columns, all)
    case "moveToStart": return try layout.moveToStart(id(), columns: columns, all)
    case "moveToEnd": return try layout.moveToEnd(id(), columns: columns, all)
    case "nextSize": return try layout.nextSize(of: id(), all).rawValue
    case "move": try layout.move(id(), to: op["to"] as! Int, columns: columns, all)
    case "resize": try layout.resize(id(), to: size(), columns: columns, all)
    case "hide": try layout.hide(id(), columns: columns, all)
    case "restore": try layout.restore(id(), columns: columns, all)
    case "insert": try layout.insert(id(), size: size(), at: op["at"] as! Int, columns: columns, all)
    case "remove": try layout.remove(id(), columns: columns, all)
    case "arrange": layout.arrange(try entries(op["order"]), columns: columns, all)
    case "reset": layout.reset(Layout(widgets: try stored(op["defaults"]), hidden: op["defaultsHidden"] as? [String] ?? []))
    default: Issue.record("no op \(op["op"]!)")
    }
    return nil
  }

  private func stored(_ value: Any?) throws -> [GridStoredEntry] {
    try #require(value as? [[String]]).map { GridStoredEntry(id: $0[0], size: $0[1]) }
  }

  private func entries(_ value: Any?) throws -> [GridEntry<Cell>] {
    try #require(value as? [[String]]).map { GridEntry(Cell(rawValue: $0[0])!, WidgetSize(rawValue: $0[1])!) }
  }

  private func placed(_ packed: [PackedGridItem<Cell>]) -> [String] {
    packed.map { "\($0.id.rawValue) \($0.row),\($0.column) \($0.columns)x\($0.rows)\($0.isBand ? " band" : "")" }
  }

  /// `"id row,column CxR[ band]"`.
  private func item(_ text: String) -> PackedGridItem<Cell> {
    let parts = text.split(separator: " "), at = parts[1].split(separator: ","), span = parts[2].split(separator: "x")
    return PackedGridItem(
      id: Cell(rawValue: String(parts[0]))!, size: .tile, row: Int(at[0])!, column: Int(at[1])!, columns: Int(span[0])!,
      rows: Int(span[1])!, isBand: parts.count > 3)
  }

  private func geometry(_ i: [String: Any]) -> GridGeometry {
    let g = (i["grid"] as! [Any]).map { ($0 as! NSNumber).doubleValue }
    return GridGeometry(
      width: g[0], columns: Int(g[1]), cell: g[2], gap: g[3], rowHeights: (i["rowHeights"] as? [Any])?.map { ($0 as! NSNumber).doubleValue } ?? [])
  }

  /// Equal numbers, to a billionth of a point.
  private func close(_ got: [Double], _ expected: Any?) -> Bool {
    guard let want = (expected as? [Any])?.map({ ($0 as! NSNumber).doubleValue }), want.count == got.count else { return false }
    return zip(got, want).allSatisfy { abs($0 - $1) < 1e-9 }
  }
}
