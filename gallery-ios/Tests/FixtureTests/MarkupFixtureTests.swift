import CoreModel
import Foundation
import Testing

/// Where a drawing lies on a photo, against what the web computes and the server magnifies.
struct MarkupFixtureTests {
  static let suite = Fixtures.suite("markup")

  @Test func theSuiteIsTheOneThisRunnerKnows() {
    #expect(Self.suite.format == 1)
    #expect(Self.suite.cases.count == 17)
    #expect(Self.suite.cases.allSatisfy { $0.tags == ["fork"] && !$0.steps.isEmpty })
  }

  @Test(arguments: suite.cases) func replay(_ c: Fixtures.Case) throws {
    for s in c.steps {
      guard s.fn == "magnify" else {
        #expect(same(try run(s.fn, s.input), s.expected), "\(s.fn) \(s.input)")
        continue
      }
      let drawn = try magnify(s.input), expected = try numbers(s.expected).map { Int($0) }
      try #require(drawn.count == expected.count)
      // A shade can round the other way.
      #expect(zip(drawn, expected).map { abs($0 - $1) }.max()! <= 1)
    }
  }

  private struct Unknown: Error { let fn: String }

  private func run(_ fn: String, _ i: [String: Any]) throws -> Any? {
    switch fn {
    case "toFrame":
      let view = try view(i)
      return try points(i["places"]).map(view.toFrame).map { [whole($0.x, 1000), whole($0.y, 1000)] } as NSArray
    case "toPhoto":
      let view = try view(i)
      return try points(i["places"]).map(view.toPhoto).map { [whole($0.x, 100_000), whole($0.y, 100_000)] } as NSArray
    case "photoMatrix": return try view(i).photoMatrix(across: try number(i["across"])).map { whole($0, 1_000_000) } as NSArray
    case "unitOf": return whole(try view(i).unit, 1_000_000)
    case "cornersFor":
      let b = try numbers(i["box"])
      return try view(i).corners(MarkupBox(x: b[0], y: b[1], width: b[2], height: b[3])).map { whole($0, 100_000) } as NSArray
    case "boxOf":
      let b = try canvas(i).box(try mark(i["mark"]))
      return [b.x, b.y, b.width, b.height].map { whole($0, 1000) } as NSArray
    case "markAt":
      let marks = try #require(i["marks"] as? [Any]).map(mark), canvas = try canvas(i), slack = try number(i["slack"])
      return try points(i["places"]).map { canvas.index(of: marks, at: $0, slack: slack) ?? -1 } as NSArray
    case "freePlace":
      let b = try numbers(i["box"]), marks = try #require(i["marks"] as? [Any]).map(mark)
      let place = try canvas(i).view.freePlace(among: marks, in: MarkupBox(x: b[0], y: b[1], width: b[2], height: b[3]))
      return [place.x, place.y].map { whole($0, 1000) } as NSArray
    case "neaten":
      guard let shape = NeatShape(try points(i["points"])) else { return nil }
      return ["kind": shape.kind.rawValue, "from": [shape.from.x, shape.from.y], "to": [shape.to.x, shape.to.y]] as NSDictionary
    case "loupeOf":
      let size = try numbers(i["size"]), loupe = try #require(Loupe(try mark(i["mark"]), width: size[0], height: size[1]))
      return [loupe.x, loupe.y, loupe.radius].map { whole($0, 1_000_000) } as NSArray
    default: throw Unknown(fn: fn)
    }
  }

  private func magnify(_ i: [String: Any]) throws -> [Int] {
    let photo = try #require(Self.suite.resolve(i["photo"]) as? [String: Any])
    let width = try #require(photo["width"] as? Int), height = try #require(photo["height"] as? Int)
    let colors = try numbers(photo["colors"]).map { UInt8($0) }
    // Rows with room at their end, as Core Graphics makes them.
    let row = width * 4 + 12
    var pixels = [UInt8](repeating: 255, count: row * height)
    for (n, value) in colors.enumerated() { pixels[n / 3 / width * row + n / 3 % width * 4 + n % 3] = value }
    let loupes = try #require(i["loupes"] as? [Any]).map { each in
      let n = try numbers(each)
      return Loupe(x: n[0], y: n[1], radius: n[2])
    }
    let degrees = try number(i["degrees"])
    pixels.withUnsafeMutableBufferPointer {
      Loupe.magnify($0.baseAddress!, bytesPerRow: row, width: width, height: height, loupes, degrees: degrees)
    }
    return colors.indices.map { n in Int(pixels[n / 3 / width * row + n / 3 % width * 4 + n % 3]) }
  }

  private func view(_ i: [String: Any]) throws -> MarkupView {
    let v = try #require(i["view"] as? [Any])
    return MarkupView(
      width: try number(v[0]), height: try number(v[1]), degrees: try number(v[2]), mirrorsAcross: try #require(v[3] as? Bool),
      mirrorsDown: try #require(v[4] as? Bool), rotation: try #require(v[5] as? Int))
  }

  private func canvas(_ i: [String: Any]) throws -> MarkupCanvas { MarkupCanvas(try view(i)) { _, _, _ in 0 } }

  private func mark(_ value: Any?) throws -> MarkupMark {
    let m = try #require(value as? [String: Any])
    let kind = try #require(MarkupKind(rawValue: m["kind"] as? String ?? ""))
    return MarkupMark(kind, points: try numbers(m["points"]), width: (m["width"] as? NSNumber)?.doubleValue ?? 10)
  }

  private func points(_ value: Any?) throws -> [MarkupPoint] {
    try #require(value as? [Any]).map {
      let n = try numbers($0)
      return MarkupPoint(n[0], n[1])
    }
  }

  /// Halves up, never minus zero.
  private func whole(_ value: Double, _ parts: Double) -> Int { Int((value * parts + 0.5).rounded(.down)) }
  private func number(_ value: Any?) throws -> Double { try #require(value as? NSNumber).doubleValue }
  private func numbers(_ value: Any?) throws -> [Double] { try #require(value as? [NSNumber]).map(\.doubleValue) }
}
