import CoreModel
import Foundation
import Testing

/// The Portrait tab's arithmetic against what the web computes and the server draws.
struct PortraitFixtureTests {
  static let suite = Fixtures.suite("portrait")

  @Test func theSuiteIsTheOneThisRunnerKnows() {
    #expect(Self.suite.format == 1)
    #expect(Self.suite.cases.count == 16)
    #expect(Self.suite.cases.allSatisfy { $0.tags == ["fork"] && !$0.steps.isEmpty })
  }

  @Test(arguments: suite.cases) func replay(_ c: Fixtures.Case) throws {
    for s in c.steps {
      guard s.fn == "drawPortrait" else {
        #expect(same(try run(s.fn, s.input), s.expected), "\(s.fn) \(s.input)")
        continue
      }
      let drawn = try draw(s.input), expected = try numbers(s.expected).map { Int($0) }
      try #require(drawn.count == expected.count)
      // A shade can round the other way.
      #expect(zip(drawn, expected).map { abs($0 - $1) }.max()! <= 1)
    }
  }

  private struct Unknown: Error { let fn: String }

  private func run(_ fn: String, _ i: [String: Any]) throws -> Any {
    switch fn {
    case "findAim":
      let faces = try #require(i["faces"] as? [Any]).map { face in
        let n = try numbers(face)
        return UnitRect(x: n[0] / 100, y: n[1] / 100, width: (n[2] - n[0]) / 100, height: (n[3] - n[1]) / 100)
      }
      let aim = PortraitAim(try depth(i), faces: faces)
      return [Int(aim.focus), whole(aim.lightX), whole(aim.lightY), whole(aim.lightSize)] as NSArray
    case "depthAt": return Int(try depth(i).near(try number(i["x"]), try number(i["y"])))
    case "unstraightened":
      let place = Straighten.undo(
        x: try number(i["x"]), y: try number(i["y"]), width: try number(i["width"]), height: try number(i["height"]),
        degrees: try number(i["degrees"]))
      return [whole(place.x), whole(place.y)] as NSArray
    case "aperture": return Portrait.aperture(try number(i["blur"]))
    default: throw Unknown(fn: fn)
    }
  }

  private func draw(_ i: [String: Any]) throws -> [Int] {
    let photo = try #require(Self.suite.resolve(i["photo"]) as? [String: Any])
    let width = try #require(photo["width"] as? Int), height = try #require(photo["height"] as? Int)
    var pixels = try #require(photo["runs"] as? [Any]).flatMap { run in
      let n = try numbers(run)
      return Array(repeating: n.prefix(3).map { UInt8($0) } + [255], count: Int(n[3])).flatMap(\.self)
    }
    let p = try #require(i["portrait"] as? [String: Any])
    let light = try #require(PortraitLight(rawValue: p["light"] as? String ?? ""))
    let portrait = Portrait(
      blur: try number(p["blur"]), backdrop: try number(p["backdrop"]), focus: try number(p["focus"]),
      light: light, lightStrength: try number(p["lightStrength"]),
      lightX: try number(p["lightX"]), lightY: try number(p["lightY"]), lightSize: try number(p["lightSize"]))
    let depth = try depth(i), degrees = try number(i["degrees"])
    pixels.withUnsafeMutableBufferPointer {
      let work = PortraitWork($0.baseAddress!, bytesPerRow: width * 4, width: width, height: height, depth: depth, degrees: degrees)
      let blurs = portrait.blur > 0 ? work.blurs(blur: portrait.blur, focus: portrait.focus) : nil
      PortraitPainter(portrait, work, blurs: blurs, width: width, height: height)
        .paint($0.baseAddress!, bytesPerRow: width * 4, rows: 0..<height)
    }
    return pixels.enumerated().filter { $0.offset % 4 != 3 && $0.offset / 4 % 23 == 0 }.map { Int($0.element) }
  }

  private func depth(_ i: [String: Any]) throws -> DepthMap {
    let map = try #require(Self.suite.resolve(i["depth"]) as? [String: Any])
    let width = try #require(map["width"] as? Int), height = try #require(map["height"] as? Int)
    let values = try numbers(map["values"]).map { UInt8($0) }
    return try #require(DepthMap(values: values, width: width, height: height))
  }

  /// In millionths, halves up.
  private func whole(_ value: Double) -> Int { Int((value * 1_000_000 + 0.5).rounded(.down)) }
  private func number(_ value: Any?) throws -> Double { try #require(value as? NSNumber).doubleValue }
  private func numbers(_ value: Any?) throws -> [Double] { try #require(value as? [NSNumber]).map(\.doubleValue) }
}
