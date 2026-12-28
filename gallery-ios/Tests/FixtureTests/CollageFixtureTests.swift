import CoreModel
import Foundation
import Testing

/// The collage's geometry against what the web computes: lengths in thousandths of a page unit, views in millionths.
struct CollageFixtureTests {
  static let suite = Fixtures.suite("collage")

  @Test func theSuiteIsTheOneThisRunnerKnows() {
    #expect(Self.suite.format == 1)
    #expect(Self.suite.cases.count == 20)
    #expect(Self.suite.cases.allSatisfy { $0.tags == ["fork"] && !$0.steps.isEmpty })
  }

  @Test(arguments: suite.cases) func replay(_ c: Fixtures.Case) throws {
    for s in c.steps { #expect(same(try run(s.fn, s.input), s.expected), "\(s.fn) \(s.input)") }
  }

  private func run(_ fn: String, _ i: [String: Any]) throws -> Any {
    switch fn {
    case "getFrames":
      return Collage.frames(try layout(i), count: try #require(i["count"] as? Int), page: try page(i)).map(wire) as NSArray
    case "titleBox":
      let page = i["page"] == nil ? Collage.Page(ratio: try number(i["ratio"]), gap: 0, hasTitle: true) : try page(i)
      return wire(page.titleBox)
    case "getLines":
      return Collage.lines(try layout(i), count: try #require(i["count"] as? Int), page: try page(i)).map(wire) as NSArray
    case "cropFor":
      return wire(Collage.crop(try size(i["photo"]), in: try frame(i).box, try view(i)))
    case "dragView":
      let by = try numbers(i["by"])
      let v = Collage.drag(try size(i["photo"]), in: try frame(i), try view(i), by: by[0], by[1])
      return whole(1_000_000, [v.x, v.y, v.zoom])
    case "arrange":
      let photos = try sizes(i)
      return Collage.arrange(photos, in: Collage.frames(try layout(i), count: photos.count, page: try page(i))).order as NSArray
    case "suggestLayout":
      let found = Collage.suggest(try sizes(i), page: try page(i))
      return ["layout": found.layout.rawValue, "order": found.order] as NSDictionary
    default:
      throw Unknown(fn: fn)
    }
  }

  private struct Unknown: Error { let fn: String }

  private func number(_ value: Any?) throws -> Double { try #require(value as? NSNumber).doubleValue }
  private func numbers(_ value: Any?) throws -> [Double] { try #require(value as? [NSNumber]).map(\.doubleValue) }

  private func size(_ value: Any?) throws -> Collage.Size {
    let n = try numbers(value)
    return Collage.Size(n[0], n[1])
  }

  private func sizes(_ i: [String: Any]) throws -> [Collage.Size] { try #require(i["photos"] as? [Any]).map(size) }

  private func page(_ i: [String: Any]) throws -> Collage.Page {
    let p = try #require(i["page"] as? [String: Any])
    var page = Collage.Page(ratio: try number(p["ratio"]), gap: try number(p["gap"]), hasTitle: try #require(p["hasTitle"] as? Bool))
    if let place = p["titlePlace"] as? String { page.titlePlace = try #require(Collage.TitlePlace(rawValue: place)) }
    if let size = p["titleSize"] { page.titleSize = try number(size) }
    if let cuts = p["cuts"] { page.cuts = try #require(cuts as? [String: Any]).mapValues(number) }
    return page
  }

  /// A layout of a later version is drawn as the first one, as on the web.
  private func layout(_ i: [String: Any]) throws -> Collage.Layout {
    Collage.Layout(rawValue: try #require(i["layout"] as? String)) ?? .grid1
  }

  private func frame(_ i: [String: Any]) throws -> Collage.Frame {
    let f = try #require(i["frame"] as? [String: Any]), n = try numbers(f["box"])
    let turn = try f["turn"].map(number) ?? 0
    return Collage.Frame(box: Collage.Box(x: n[0], y: n[1], width: n[2], height: n[3]), turn: turn)
  }

  private func view(_ i: [String: Any]) throws -> Collage.View {
    let n = try numbers(i["view"])
    return Collage.View(x: n[0], y: n[1], zoom: n[2])
  }

  private func whole(_ scale: Double, _ values: [Double]) -> NSArray {
    values.map { Int(($0 * scale + 0.5).rounded(.down)) } as NSArray
  }

  private func wire(_ b: Collage.Box) -> NSArray { whole(1000, [b.x, b.y, b.width, b.height]) }

  private func wire(_ l: Collage.Line) -> NSDictionary {
    [
      "id": l.id, "axis": l.axis.rawValue, "parts": whole(1_000_000, [l.at, l.start, l.min, l.max]), "length": whole(1000, [l.length])[0],
      "box": wire(l.box),
    ]
  }

  private func wire(_ f: Collage.Frame) -> NSDictionary {
    var out: [String: Any] = ["box": wire(f.box)]
    if f.turn != 0 { out["turn"] = Int(f.turn) }
    if f.isRound { out["isRound"] = true }
    if f.isSquare { out["isSquare"] = true }
    if let outline = f.outline { out["outline"] = outline.map { whole(1000, [$0.x, $0.y]) } }
    if let rim = f.rim { out["rim"] = whole(1000, [rim])[0] }
    if let paper = f.paper { out["paper"] = whole(1000, [paper.edge, paper.bottom]) }
    return out as NSDictionary
  }
}
