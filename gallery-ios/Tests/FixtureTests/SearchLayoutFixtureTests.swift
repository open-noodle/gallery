@testable import CoreModel
import Foundation
import Testing

/// The Filters page's grid: the packer, the stored layout and its edits, the gap, resizing, and the catalogue of widgets
/// (gallery-android/fixtures/search_layout).
struct SearchLayoutFixtureTests {
  static let suite = Fixtures.suite("search_layout")
  static let functions: Set<String> = [
    "pack", "spans", "layout", "landedCentres", "inserting", "gap", "gapDrop", "resized", "autoscroll", "catalogue", "countWithout", "shown",
    "requires",
  ]

  @Test(arguments: suite.cases) func replay(_ c: Fixtures.Case) {
    for (at, step) in c.steps.enumerated() {
      #expect(jsonText(Self.run(step.fn, step.input)) == jsonText(step.expected), "step \(at + 1), \(step.fn)")
    }
  }

  static func run(_ fn: String, _ input: [String: Any]) -> Any? {
    func number(_ key: String) -> Double { double(input[key]!) }
    let lifted = input["lifted"] as? Int ?? 0
    switch fn {
    case "pack": return ["placed": SearchLayout.pack(entries(input["entries"]!), columns: input["columns"] as! Int).map(text)]
    case "spans":
      let spans = WidgetSize.allCases.map { $0.span(columns: input["columns"] as! Int) }
      return ["spans": spans.map { "\($0.columns)x\($0.rows)" }]
    case "layout": return ["results": layout(input)]
    case "landedCentres":
      let centres = grid(input).landedCentres(entries(input["entries"]!), lifted: lifted)
      return input["only"] as? String == "x" ? ["x": centres.map { plain($0.x) }] : ["centres": centres.map { [plain($0.x), plain($0.y)] }]
    case "inserting":
      return ["ids": SearchLayout.inserting(entries(input["entries"]!), lifted: lifted, at: input["at"] as! Int).map(\.id.rawValue)]
    case "gap":
      var gap = GapChooser(at: input["at"] as! Int, lead: number("lead"), delay: number("delay")), moved: [Bool] = [], index: [Int] = []
      for update in input["updates"] as! [[String: Any]] {
        moved.append(gap.update((update["distances"] as! [Any]).map(double), now: double(update["now"]!)))
        index.append(gap.index)
      }
      return ["moved": moved, "index": index]
    case "gapDrop":
      let grid = grid(input), list = entries(input["entries"]!), copy = (input["copy"] as! [Any]).map(double)
      let distances = grid.landedCentres(list, lifted: lifted).map { hypot($0.x - copy[0], $0.y - copy[1]) }
      var gap = GapChooser(at: lifted, lead: number("lead"), delay: number("delay"))
      for time in input["times"] as! [Any] { _ = gap.update(distances, now: double(time)) }
      let packed = SearchLayout.pack(SearchLayout.inserting(list, lifted: lifted, at: gap.index), columns: grid.columns)
      return ["liftedColumn": packed.first { $0.id == list[lifted].id }!.column]
    case "resized":
      let pitch = (input["pitch"] as! [Any]).map(double)
      return ["size": id(input["id"]!).descriptor.resized(
        from: size(input["from"]!), current: size(input["current"]!), moved: GridPoint(x: number("dx"), y: number("dy")),
        pitch: GridPoint(x: pitch[0], y: pitch[1]), columns: input["columns"] as! Int, nearRightEdge: input["nearRightEdge"] as! Bool,
        bias: number("bias"), room: input["room"].map(double) ?? .infinity
      ).rawValue]
    case "autoscroll":
      return ["speed": plain(Autoscroll.speed(
        zone: number("zone"), most: number("most"), finger: number("finger"), top: number("top"), bottom: number("bottom")))]
    case "catalogue": return Dictionary(uniqueKeysWithValues: (input["ask"] as! [String]).map { ($0, catalogue($0)) })
    case "countWithout":
      let options = SearchTypingFixtureTests.options(input, nil)
      return ["counts": SearchWidget.all.map { $0.countWithout(options).map { $0 as Any } ?? NSNull() }]
    case "shown":
      precondition(input["server"] as? String == "stock" && input["scope"] as? String == "photos")
      let asked = (input["ids"] as? [String])?.map(id) ?? SearchWidgetID.allCases
      let shown = SearchState().widgets(asked, in: .photos(), on: .stock, options: .unsupported, wholeScope: nil)
      return ["ids": shown.map(\.descriptor.id.rawValue)]
    case "requires":
      let widget = id(input["id"]!).descriptor
      return ["stock": widget.requires(.stock), "gallery": widget.requires(SearchServer(isGallery: true, hasOptions: true, localTakenRange: true))]
    default: preconditionFailure("no function \(fn)")
    }
  }

  private static func catalogue(_ fact: String) -> Any {
    switch fact {
    case "ids": SearchWidgetID.allCases.map(\.rawValue)
    case "sizeNameKeys": WidgetSize.allCases.map(\.nameKey)
    case "sizeSpans": WidgetSize.allCases.map { "\($0.columns)x\($0.rows)" }
    case "sizes": Dictionary(uniqueKeysWithValues: SearchWidget.all.map {
      ($0.id.rawValue, ["offered": $0.sizes.map(\.rawValue), "default": $0.defaultSize.rawValue] as [String: Any])
    })
    case "defaultLayout": pairs(SearchWidget.defaultLayout)
    case "defaultQuick": SearchWidget.defaultQuick.map(\.rawValue)
    case "introducedHidden": SearchWidget.all.filter { $0.introduced == .hidden }.map(\.id.rawValue)
    case "adjustable": SearchWidget.all.filter(\.adjustable).map(\.id.rawValue)
    case "waitingForLists": SearchWidget.all.filter { $0.options(SearchOptions()) == nil }.map(\.id.rawValue)
    default: preconditionFailure("no fact \(fact)")
    }
  }

  /// One layout, read from `text`, that the operations change one after the other.
  private static func layout(_ input: [String: Any]) -> [Any] {
    let hidden = Set((input["introducedHidden"] as? [String] ?? []).map(id)), gated = Set((input["gated"] as? [String] ?? []).map(id))
    let catalogue = ((input["catalogue"] as? [String])?.map(id) ?? SearchWidgetID.allCases)
      .map { hidden.contains($0) ? $0.descriptor.introduced(.hidden) : $0.descriptor }
    let shown: (SearchWidgetID) -> Bool = { !gated.contains($0) }
    var layout = SearchLayout.read(input["text"] as? String, catalogue: catalogue)
    return (input["ops"] as! [[String: Any]]).map { op -> Any in
      func limited(_ list: [Any]) -> [Any] { (op["limit"] as? Int).map { Array(list.prefix($0)) } ?? list }
      func done(_ edit: Void) -> Any { NSNull() }
      let which = op["id"].map(id) ?? .people, to = op["to"] as? Int ?? 0
      switch op["op"] as! String {
      case "readable": return layout.isReadable
      case "edited": return layout.isEdited
      case "drawn": return limited(pairs(layout.drawn(shown)))
      case "drawnIds": return limited(layout.drawn(shown).map(\.id.rawValue))
      case "drawnHas": return layout.drawn(shown).contains { $0.id == which }
      case "drawnFirst": return pairs(layout.drawn(shown)).first!
      case "drawnLast": return pairs(layout.drawn(shown)).last!
      case "hiddenIds": return layout.hiddenIds(shown).map(\.rawValue)
      case "quickIds": return layout.quickIds.map(\.rawValue)
      case "quickDrawn": return layout.quickDrawn(shown).map(\.rawValue)
      case "storedQuick": return layout.quick
      case "isQuickFull": return layout.isQuickFull(shown)
      case "isNew": return SearchWidgetID.allCases.filter(layout.isNew.contains).map(\.rawValue)
      case "toStore": return layout.toStore.map { $0 as Any } ?? NSNull()
      case "text": return layout.text
      case "stored": return ["widgets": stored(layout), "hidden": layout.hidden, "quick": layout.quick] as [String: Any]
      case "packed": return limited(SearchLayout.pack(layout.drawn(shown)).map(text))
      case "inPackedOrder": return stored(layout.inPackedOrder(shown))
      case "position": return layout.position(of: which, shown).map { [$0.index, $0.count] as Any } ?? NSNull()
      case "roundTrips":
        let back = SearchLayout.read(layout.toStore)
        return back.widgets == layout.widgets && back.hidden == layout.hidden && back.quick == layout.quick
      case "stepSize":
        let next = layout.nextSize(of: which, shown)
        layout.resize(which, to: next, shown)
        return next.rawValue
      case "markEdited": return done(layout.isEdited = true)
      case "move": return done(layout.move(which, to: to, shown))
      case "resize": return done(layout.resize(which, to: size(op["size"]!), shown))
      case "hide": return done(layout.hide(which, shown))
      case "restore": return done(layout.restore(which, shown))
      case "reset": return done(layout.reset())
      case "removeQuick": return done(layout.removeQuick(which))
      case "moveQuick": return done(layout.moveQuick(which, to: to, shown))
      case "addQuick": return layout.addQuick(which, shown)
      case "moveEarlier": return layout.moveEarlier(which, shown)
      case "moveLater": return layout.moveLater(which, shown)
      case "moveToStart": return layout.moveToStart(which, shown)
      case "moveToEnd": return layout.moveToEnd(which, shown)
      case let name: preconditionFailure("no operation \(name)")
      }
    }
  }

  // MARK: As the fixture writes it

  private static func id(_ name: Any) -> SearchWidgetID { SearchWidgetID(rawValue: name as! String)! }
  private static func size(_ name: Any) -> WidgetSize { WidgetSize(rawValue: name as! String)! }
  private static func double(_ value: Any) -> Double { (value as! NSNumber).doubleValue }
  /// A whole number is written as one.
  private static func plain(_ value: Double) -> Any { Int(exactly: value).map { $0 as Any } ?? value }
  private static func entries(_ list: Any) -> [WidgetEntry] { (list as! [[String]]).map { WidgetEntry(id($0[0]), size($0[1])) } }
  private static func pairs(_ list: [WidgetEntry]) -> [Any] { list.map { [$0.id.rawValue, $0.size.rawValue] } }
  private static func stored(_ layout: SearchLayout) -> [Any] { layout.widgets.map { [$0.id, $0.size] } }
  private static func text(_ p: PackedWidget) -> String { "\(p.id.rawValue) \(p.row),\(p.column) \(p.columns)x\(p.rows)" }

  private static func grid(_ input: [String: Any]) -> GridGeometry {
    let grid = input["grid"] as! [String: Any]
    return GridGeometry(width: double(grid["width"]!), columns: grid["columns"] as! Int, cell: double(grid["cell"]!), gap: double(grid["gap"]!))
  }
}
