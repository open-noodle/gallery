import CoreModel
import Foundation
import Testing

/// A film's arithmetic against what the web computes, in millionths.
struct FilmFixtureTests {
  static let suite = Fixtures.suite("film")

  @Test func theSuiteIsTheOneThisRunnerKnows() {
    #expect(Self.suite.format == 1)
    #expect(Self.suite.cases.count == 10)
    #expect(Self.suite.cases.allSatisfy { $0.tags == ["fork"] && !$0.steps.isEmpty })
  }

  @Test(arguments: suite.cases) func replay(_ c: Fixtures.Case) throws {
    for s in c.steps { #expect(same(try run(s.fn, s.input), s.expected), "\(s.fn) \(s.input)") }
  }

  private func run(_ fn: String, _ i: [String: Any]) throws -> Any {
    switch fn {
    case "holdFor":
      let name = try #require(i["pace"] as? String), pace = try #require(Film.Pace(rawValue: name))
      let beat = try (i["track"] as? [String: Any]).map { try beat($0) }
      return whole(pace.hold(to: beat))
    case "suggestShape":
      return Film.Shape.suggested(for: try #require(i["photos"] as? [Any]).map(size)).rawValue
    case "fillsFrame":
      return Film.fills(try size(i["frame"]), with: try size(i["photo"]))
    case "shotsAt":
      return try film(i).shots(at: number(i["time"])).map { [$0.index, whole($0.zoom), whole($0.opacity), whole($0.at)] } as NSArray
    case "titleAt":
      return whole(try film(i).title(at: number(i["time"])))
    case "lightAt":
      return whole(try film(i).light(at: number(i["time"])))
    case "filmLength":
      return whole(try film(i).length)
    case "musicAt":
      return whole(try film(i).music(at: number(i["time"]), heard: try #require(i["heard"] as? [Int])))
    case "mostHolds":
      return try Film.Clip.most(number(i["seconds"]), number(i["hold"]))
    case "clipOf":
      let choice = Film.ClipChoice(start: (i["start"] as? NSNumber)?.doubleValue, holds: i["chosen"] as? Int)
      let clip = try Film.Clip(choice, seconds: number(i["seconds"]), hold: number(i["hold"]))
      return [whole(clip.start), clip.holds, whole(clip.room)] as NSArray
    case "linesOf":
      // Every sign is one wide.
      let text = try #require(i["text"] as? String)
      return Film.lines(of: text, width: try number(i["width"])) { Double($0.unicodeScalars.count) } as NSArray
    default:
      throw Unknown(fn: fn)
    }
  }

  private struct Unknown: Error { let fn: String }

  private func number(_ value: Any?) throws -> Double { try #require(value as? NSNumber).doubleValue }

  private func size(_ value: Any?) throws -> Collage.Size {
    let n = try #require(value as? [NSNumber]).map(\.doubleValue)
    return Collage.Size(n[0], n[1])
  }

  private func beat(_ track: [String: Any]) throws -> Film.Beat {
    let beats = try #require(track["beats"] as? Int), samples = try #require(track["samples"] as? Int)
    return Film.Beat(bpm: try number(track["bpm"]), beats: beats, samples: samples)
  }

  private func film(_ i: [String: Any]) throws -> Film {
    Film(holds: try #require(i["holds"] as? [Int]), hold: try number(i["hold"]))
  }

  private func whole(_ value: Double) -> Int { Int((value * 1_000_000 + 0.5).rounded(.down)) }
}
