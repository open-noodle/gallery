import CoreModel
import Foundation
import Testing

/// What the History list calls a step, the same in both apps.
struct EditStepsFixtureTests {
  static let suite = Fixtures.suite("edit_steps")
  private static let size = PixelSize(width: 4000, height: 3000)

  @Test func theSuiteIsTheOneThisRunnerKnows() {
    #expect(Self.suite.format == 1)
    #expect(Self.suite.cases.count == 42)
    #expect(Self.suite.cases.allSatisfy { $0.tags == ["fork"] && !$0.steps.isEmpty })
  }

  @Test(arguments: suite.cases) func replay(_ c: Fixtures.Case) throws {
    for s in c.steps {
      #expect(s.fn == "editStep", "no runner for \(s.fn)")
      let step = EditStep(from: try draft(s.input["before"]), to: try draft(s.input["after"]))
      #expect(same(wire(step), s.expected), "\(c.id): \(step)")
    }
  }

  private func number(_ value: Any?) throws -> Double { try #require(value as? NSNumber).doubleValue }

  private func look(_ value: Any) throws -> AppliedLook {
    let pair = try #require(value as? [Any])
    return AppliedLook(try #require(Look(rawValue: pair[0] as? String ?? "")), strength: try number(pair[1]))
  }

  private func draft(_ value: Any?) throws -> EditDraft {
    let i = try #require(value as? [String: Any])
    var out = EditDraft(transform: TransformDraft(size: Self.size), isReset: i["reset"] as? Bool ?? false)
    if let chosen = try i["look"].map(look) {
      out.look = chosen
      out.adjust = chosen.look.adjust(strength: chosen.strength)
    }
    if let was = try i["lookColours"].map(look) { out.adjust = was.look.adjust(strength: was.strength) }
    for (name, value) in i["adjust"] as? [String: Any] ?? [:] {
      switch name {
      case "invert": out.adjust.invert = true
      case "straighten": out.adjust.straighten = try number(value)
      default: out.adjust[try #require(ImageAdjust.Amount(rawValue: name))] = try number(value)
      }
    }
    if let p = i["portrait"] as? [String: Any] {
      var portrait = Portrait.none
      if let light = p["light"] as? String { portrait.light = try #require(PortraitLight(rawValue: light)) }
      if let v = p["lightStrength"] { portrait.lightStrength = try number(v) }
      if let v = p["blur"] { portrait.blur = try number(v) }
      if let v = p["backdrop"] { portrait.backdrop = try number(v) }
      if let v = p["focus"] { portrait.focus = try number(v) }
      if let v = p["lightX"] { portrait.lightX = try number(v) }
      out.adjust.portrait = portrait
    }
    for name in i["turn"] as? [String] ?? [] {
      let turn = try #require(out.transform?.turn)
      switch name {
      case "left": out.transform?.turn = turn.rotated(quarterTurns: 3)
      case "right": out.transform?.turn = turn.rotated(quarterTurns: 1)
      case "flipH": out.transform?.flip(.horizontal)
      case "flipV": out.transform?.flip(.vertical)
      default: Issue.record("no turn \(name)")
      }
    }
    if let c = try (i["crop"] as? [Any])?.map(number) { out.transform?.crop = UnitRect(x: c[0], y: c[1], width: c[2], height: c[3]) }
    if let ratio = i["ratio"] as? String { out.transform?.ratio = try #require(CropRatio.allCases.first { name($0) == ratio }) }
    if let t = try (i["trim"] as? [Any])?.map(number) { out.trim = TrimRange(duration: 10, start: t[0], end: t[1]) }
    out.marks = try (i["marks"] as? [String] ?? []).map { mark in
      if mark == "sticker" { return MarkupMark(.text, points: [0.5, 0.5], color: "#ffffff", text: "🎉") }
      let parts = mark.split(separator: ":").map(String.init), kind = try #require(MarkupKind(rawValue: parts[0]))
      return MarkupMark(
        kind, points: [0.1, 0.1, 0.5, parts.count > 2 ? 0.6 : 0.5], color: "#ffffff", text: kind == .text ? parts.last : nil,
        lens: kind == .lens ? LensId(rawValue: parts[1]) : nil)
    }
    return out
  }

  private func name(_ ratio: CropRatio) -> String? { ratio.parts.map { "\($0.0):\($0.1)" } }

  private func wire(_ step: EditStep) -> NSDictionary {
    func made(_ step: String, of: String? = nil, _ value: Double? = nil) -> NSDictionary {
      var out: [String: Any] = ["step": step]
      if let of { out["of"] = of }
      if let value { out["value"] = value }
      return out as NSDictionary
    }
    return switch step {
    case .reset: made("reset")
    case .auto: made("auto")
    case .original: made("original")
    case let .look(l): made("look", of: l.look.rawValue, l.strength)
    case let .amount(a, v): made("amount", of: a.rawValue, v)
    case .invert: made("invert")
    case let .straighten(v): made("straighten", v)
    case let .rotate(clockwise): made(clockwise ? "rotateRight" : "rotateLeft")
    case let .flip(axis): made(axis == .horizontal ? "flipHorizontal" : "flipVertical")
    case let .crop(ratio): made("crop", of: name(ratio))
    case .trim: made("trim")
    case let .mark(kind): made("mark", of: kind.rawValue)
    case .sticker: made("mark", of: "sticker")
    case .markChanged: made("markChanged")
    case .markErased: made("markErased")
    case let .light(l): made("light", of: l.rawValue)
    case let .lightStrength(v): made("lightStrength", v)
    case let .blur(v): made("blur", v)
    case let .backdrop(v): made("backdrop", v)
    case let .focus(v): made("focus", v)
    }
  }
}
