import Foundation
import Testing
@testable import CoreModel

/// Where a lens lies on a face and what it bends, against what the web computes and the server bends.
struct LensesFixtureTests {
  static let suite = Fixtures.suite("lenses")

  @Test func theSuiteIsTheOneThisRunnerKnows() {
    #expect(Self.suite.format == 1)
    #expect(Self.suite.cases.count == 18)
    #expect(Self.suite.cases.allSatisfy { $0.tags == ["fork"] && !$0.steps.isEmpty })
  }

  @Test(arguments: suite.cases) func replay(_ c: Fixtures.Case) throws {
    for s in c.steps {
      guard s.fn == "bend" else {
        #expect(same(try run(s.fn, s.input), s.expected), "\(s.fn) \(s.input)")
        continue
      }
      let drawn = try bend(s.input), expected = try numbers(s.expected).map { Int($0) }
      try #require(drawn.count == expected.count)
      // A shade can round the other way.
      #expect(zip(drawn, expected).map { abs($0 - $1) }.max()! <= 1)
    }
  }

  private struct Unknown: Error { let fn: String }

  private func run(_ fn: String, _ i: [String: Any]) throws -> Any? {
    switch fn {
    case "boxOf":
      let b = try MarkupCanvas(view(i)) { _, _, _ in 0 }.box(mark(i["mark"]))
      return [b.x, b.y, b.width, b.height].map { whole($0, 1000) } as NSArray
    case "belowOf":
      let view = try view(i), at = LensFace(try mark(i["mark"]), view).below(view)
      return [whole(at.place.x, 1000), whole(at.place.y, 1000), whole(at.size, 1000)] as NSArray
    case "bendsOf":
      return try LensBend.all(mark(i["mark"]), view(i)).map { bend in
        bend.points.map { whole($0, 100_000) } + [whole(bend.across, 1_000_000), whole(bend.down, 1_000_000)]
      } as NSArray
    case "markAt":
      let marks = try #require(i["marks"] as? [Any]).map(mark), canvas = MarkupCanvas(try view(i)) { _, _, _ in 0 }
      let slack = try #require(i["slack"] as? NSNumber).doubleValue, isLenses = try #require(i["isLenses"] as? Bool)
      return try #require(i["places"] as? [Any]).map {
        let place = try numbers($0)
        return canvas.index(of: marks, at: MarkupPoint(place[0], place[1]), slack: slack, isLenses: isLenses) ?? -1
      } as NSArray
    case "chance":
      return try #require(i["numbers"] as? [[Int]]).map { whole(lensChance($0[0], $0[1]), 1_000_000) } as NSArray
    default: throw Unknown(fn: fn)
    }
  }

  private func bend(_ i: [String: Any]) throws -> [Int] {
    let photo = try #require(Self.suite.resolve(i["photo"]) as? [String: Any])
    let width = try #require(photo["width"] as? Int), height = try #require(photo["height"] as? Int)
    let colors = try numbers(photo["colors"]).map { UInt8($0) }
    // Rows with room at their end, as Core Graphics makes them.
    let row = width * 4 + 12
    var pixels = [UInt8](repeating: 255, count: row * height)
    for (n, value) in colors.enumerated() { pixels[n / 3 / width * row + n / 3 % width * 4 + n % 3] = value }
    let bends = try #require(i["bends"] as? [Any]).map { each in
      let n = try numbers(each)
      return LensBend(points: Array(n[..<4]), across: n[4], down: n[5])
    }
    let degrees = try #require(i["degrees"] as? NSNumber).doubleValue
    pixels.withUnsafeMutableBufferPointer {
      LensBend.bend($0.baseAddress!, bytesPerRow: row, width: width, height: height, bends, degrees: degrees)
    }
    return colors.indices.map { n in Int(pixels[n / 3 / width * row + n / 3 % width * 4 + n % 3]) }
  }

  private func view(_ i: [String: Any]) throws -> MarkupView {
    let v = try #require(i["view"] as? [Any]), n = v.map { ($0 as? NSNumber)?.doubleValue ?? 0 }
    return MarkupView(
      width: n[0], height: n[1], degrees: n[2], mirrorsAcross: try #require(v[3] as? Bool), mirrorsDown: try #require(v[4] as? Bool),
      rotation: Int(n[5]))
  }

  private func mark(_ value: Any?) throws -> MarkupMark {
    let m = try #require(value as? [String: Any])
    let lens = try (m["lens"] as? String).map { try #require(LensId(rawValue: $0)) }
    let kind = try #require(MarkupKind(rawValue: m["kind"] as? String ?? "lens"))
    return MarkupMark(kind, points: try numbers(m["points"]), opacity: (m["opacity"] as? NSNumber)?.doubleValue ?? 100, lens: lens)
  }

  /// Halves up, never minus zero.
  private func whole(_ value: Double, _ parts: Double) -> Int { Int((value * parts + 0.5).rounded(.down)) }
  private func numbers(_ value: Any?) throws -> [Double] { try #require(value as? [NSNumber]).map(\.doubleValue) }
}
