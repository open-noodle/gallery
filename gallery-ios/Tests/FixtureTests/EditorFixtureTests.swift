import CoreModel
import Foundation
import Testing

/// The editor's arithmetic against what the web computes: colours, looks, Auto, straightening and guide lines.
struct EditorFixtureTests {
  static let suite = Fixtures.suite("editor")

  @Test func theSuiteIsTheOneThisRunnerKnows() {
    #expect(Self.suite.format == 1)
    #expect(Self.suite.cases.count == 85)
    #expect(Self.suite.cases.allSatisfy { $0.tags == ["fork"] && !$0.steps.isEmpty })
  }

  @Test(arguments: suite.cases) func replay(_ c: Fixtures.Case) throws {
    for s in c.steps { #expect(same(try run(s.fn, s.input), s.expected), "\(s.fn) \(s.input)") }
  }

  private struct Unknown: Error { let fn: String }

  private func run(_ fn: String, _ i: [String: Any]) throws -> Any {
    switch fn {
    case "adjustPixels":
      let width = try #require(i["width"] as? Int)
      var pixels = Self.rgba(try numbers(i["pixels"]).map { UInt8($0) })
      let height = pixels.count / 4 / width
      let r = try i["region"].map(numbers) ?? [0, 0, 1, 1]
      let painter = AdjustPainter(
        try adjust(i["adjust"]), width: width, height: height, region: UnitRect(x: r[0], y: r[1], width: r[2], height: r[3]))
      pixels.withUnsafeMutableBufferPointer { painter.paint($0.baseAddress!, bytesPerRow: width * 4, rows: 0..<height) }
      return pixels.enumerated().filter { $0.offset % 4 != 3 }.map { Int($0.element) } as NSArray
    case "look":
      let look = try #require(Look(rawValue: i["look"] as? String ?? ""))
      return wire(look.adjust(strength: try number(i["strength"]), invert: try #require(i["invert"] as? Bool)))
    case "autoAdjust":
      return wire(autoAdjust(rgba: try runs(i["runs"]), invert: try #require(i["invert"] as? Bool)))
    case "tones":
      let tones = Tones(rgba: try runs(i["runs"])), highest = Tones.highest(ToneChannel.allCases.map { tones[$0] })
      var out: [String: Any] = ["brightness": bars(tones.brightness, Tones.highest([tones.brightness]))]
      for channel in ToneChannel.allCases { out[channel.rawValue] = bars(tones[channel], highest) }
      return out as NSDictionary
    case "straightenZoom":
      let zoom = Straighten.zoom(width: try number(i["width"]), height: try number(i["height"]), degrees: try number(i["degrees"]))
      return Int((zoom * 1_000_000 + 0.5).rounded(.down))
    case "findStraighten":
      let p = try #require(i["picture"] as? [String: Any])
      let width = try #require(p["width"] as? Int), height = try #require(p["height"] as? Int)
      let picture = Self.draw(try #require(p["kind"] as? String), width, height, lean: try number(p["lean"]))
      return Straighten.find(rgba: picture, width: width, height: height) ?? NSNull()
    case "guide":
      let guide = try #require(CropGuide(rawValue: i["guide"] as? String ?? ""))
      return guide.steps(width: try number(i["width"]), height: try number(i["height"])).map(wire) as NSArray
    default:
      throw Unknown(fn: fn)
    }
  }

  private func number(_ value: Any?) throws -> Double { try #require(value as? NSNumber).doubleValue }
  private func numbers(_ value: Any?) throws -> [Double] { try #require(value as? [NSNumber]).map(\.doubleValue) }

  private func runs(_ value: Any?) throws -> [UInt8] {
    Self.rgba(try #require(value as? [Any]).flatMap { run in
      let n = try numbers(run)
      return Array(repeating: n.prefix(3).map { UInt8($0) }, count: Int(n[3])).flatMap(\.self)
    })
  }

  private func bars(_ counts: [Int], _ highest: Int) -> NSArray {
    let heights = Tones.heights(counts, highest: highest)
    return counts.indices.filter { counts[$0] > 0 }.map { [$0, counts[$0], Int((heights[$0] * 1000).rounded())] } as NSArray
  }

  private func adjust(_ value: Any?) throws -> ImageAdjust {
    let values = try #require(value as? [String: Any])
    var out = ImageAdjust(invert: values["invert"] as? Bool ?? false)
    for amount in ImageAdjust.Amount.allCases { out[amount] = try values[amount.rawValue].map(number) ?? 0 }
    return out
  }

  private func wire(_ a: ImageAdjust) -> NSDictionary {
    var out: [String: Any] = [:]
    for amount in ImageAdjust.Amount.allCases where a[amount] != 0 { out[amount.rawValue] = Int(a[amount]) }
    if a.invert { out["invert"] = true }
    return out as NSDictionary
  }

  private func wire(_ step: CropGuide.Step) -> NSArray {
    func at(_ op: String, _ p: CropGuide.Point) -> NSArray {
      [op, Int((p.x * 1000 + 0.5).rounded(.down)), Int((p.y * 1000 + 0.5).rounded(.down))]
    }
    return switch step {
    case let .move(p): at("M", p)
    case let .line(p): at("L", p)
    case let .arc(p): at("A", p)
    case .close: ["Z"]
    }
  }

  private static func rgba(_ rgb: [UInt8]) -> [UInt8] {
    stride(from: 0, to: rgb.count, by: 3).flatMap { [rgb[$0], rgb[$0 + 1], rgb[$0 + 2], 255] }
  }

  /// The formula of `draw` in `web/src/lib/gallery/edit/editor-fixture.ts`.
  private static func draw(_ kind: String, _ width: Int, _ height: Int, lean: Double) -> [UInt8] {
    let angle = lean * .pi / 180, c = cos(angle), s = sin(angle)
    var out = [UInt8](repeating: 255, count: width * height * 4)
    var noise = 1
    for y in 0..<height {
      for x in 0..<width {
        noise = noise * 16807 % 2_147_483_647
        let cx = Double(x) + 0.5 - Double(width) / 2, cy = Double(y) + 0.5 - Double(height) / 2
        let value: Double
        switch kind {
        case "horizon": value = 60 + 140 * min(max(cy * c - cx * s + 0.5, 0), 1)
        case "walls":
          let across = cx * c + cy * s + 4000
          value = 60 + 140 * min(max(abs(across.truncatingRemainder(dividingBy: 40) - 20) - 9.5, 0), 1)
        case "texture": value = Double(noise % 256)
        default: value = 128
        }
        for channel in 0..<3 { out[(y * width + x) * 4 + channel] = UInt8((value + 0.5).rounded(.down)) }
      }
    }
    return out
  }
}
