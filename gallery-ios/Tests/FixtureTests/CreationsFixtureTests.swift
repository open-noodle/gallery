import CoreModel
import Foundation
import Testing

/// How a creation is laid out and coloured, against what the web computes.
struct CreationsFixtureTests {
  static let suite = Fixtures.suite("creations")

  @Test func theSuiteIsTheOneThisRunnerKnows() {
    #expect(Self.suite.format == 1)
    #expect(Self.suite.cases.count == 12)
    #expect(Self.suite.cases.allSatisfy { $0.tags == ["fork"] && !$0.steps.isEmpty })
  }

  @Test(arguments: suite.cases) func replay(_ c: Fixtures.Case) throws {
    for s in c.steps { #expect(same(try run(s.fn, s.input), s.expected), "\(s.fn)") }
  }

  private func run(_ fn: String, _ i: [String: Any]) throws -> Any {
    switch fn {
    case "applyLook":
      var pixels = try #require(i["pixels"] as? [NSNumber]).map(\.uint8Value)
      let look = try #require((i["look"] as? String).flatMap(CreationLook.init))
      pixels.withUnsafeMutableBufferPointer { look.apply($0) }
      return pixels.map(Int.init) as NSArray
    case "designOf":
      let make = try #require((i["make"] as? String).flatMap(Creation.Make.init))
      let sizes = try #require(i["photos"] as? [[NSNumber]]).map { Collage.Size($0[0].doubleValue, $0[1].doubleValue) }
      let (design, order) = try #require(Creation.Picture(make: make, look: .none, photos: [], place: i["place"] as? String).design(sizes))
      return [
        "layout": design.layout.rawValue, "ratio": Int((design.ratio * 1000 + 0.5).rounded(.down)), "gap": Int(design.gap),
        "background": "#" + String(format: "%06x", design.background), "title": design.title, "order": order,
      ] as NSDictionary
    case "makesFor":
      return Creation.Make.of(try #require((i["when"] as? String).flatMap(Creation.When.init))).map(\.rawValue) as NSArray
    case "flipbookSize":
      return try #require(i["photos"] as? [[NSNumber]]).map {
        let size = Creation.Flipbook.size(.init($0[0].doubleValue, $0[1].doubleValue))
        return [size.width, size.height]
      } as NSArray
    case "flipbookOrder":
      return Creation.Flipbook.order(try #require(i["count"] as? Int)) as NSArray
    case "encodeGif":
      let width = try #require(i["width"] as? Int), delay = try #require(i["delay"] as? Int)
      let images = try #require(i["frames"] as? [[Int]]).map { colors in
        Gif.Image(width: width, height: colors.count / width, pixels: colors.flatMap { [UInt8($0 >> 16), UInt8($0 >> 8 & 255), UInt8($0 & 255), 255] })
      }
      return Data(Gif.file(images, order: Creation.Flipbook.order(images.count), delay: delay)).base64EncodedString()
    default:
      throw Unknown(fn: fn)
    }
  }

  private struct Unknown: Error { let fn: String }
}
