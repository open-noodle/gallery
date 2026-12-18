import CoreAPI
import CoreModel
import Foundation
import Testing
import UITimeline
@testable import FeatureLibrary

/// The Collections page's layout as `collections_layout.json` says it answers, shared with the Android app (which replays it
/// in its slice 8). Steps marked for Android (its lead-shelf rule for untouched Albums and Spaces, `native-differs`) are
/// Android's to run; the others run here.
struct CollectionsLayoutFixtureTests {
  static let file = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
    .deletingLastPathComponent().deletingLastPathComponent()
    .appendingPathComponent("gallery-android/fixtures/collections_layout/collections_layout.json")

  struct Case: @unchecked Sendable, CustomTestStringConvertible {
    let id: String
    let tags: [String]
    let steps: [[String: Any]]
    var testDescription: String { id }
  }

  nonisolated(unsafe) static let json: [String: Any] = {
    let data = try! Data(contentsOf: file)
    return try! JSONSerialization.jsonObject(with: data) as! [String: Any]
  }()

  static let cases: [Case] = (json["cases"] as! [[String: Any]]).map {
    Case(id: $0["id"] as! String, tags: $0["tags"] as? [String] ?? [], steps: $0["steps"] as! [[String: Any]])
  }

  /// `{"dataset": name}` stands for that dataset (the untouched page's drawn lists), as in the other fixtures' inputs.
  static func resolve(_ value: Any?) -> Any? {
    if let o = value as? [String: Any] {
      if o.count == 1, let name = o["dataset"] as? String { return (json["datasets"] as? [String: Any])?[name] }
      return o.mapValues { resolve($0) as Any }
    }
    if let a = value as? [Any] { return a.map { resolve($0) as Any } }
    return value
  }

  @Test func theSuiteIsTheOneThisRunnerKnows() {
    #expect(Self.json["format"] as? Int == 1 && Self.json["suite"] as? String == "collections_layout")
    #expect(Self.cases.count == 41)
    #expect(Set(Self.cases.flatMap(\.tags)) == ["native-differs"], "the one tag this runner handles")
    // A case whose steps differ by platform is tagged so, and has a step for each.
    for c in Self.cases {
      let platforms = Set(c.steps.compactMap { ($0["input"] as? [String: Any])?["platform"] as? String })
      if !platforms.isEmpty { #expect(c.tags.contains("native-differs"), "\(c.id)") }
    }
    #expect(Self.cases.contains { c in c.steps.contains { ($0["input"] as? [String: Any])?["platform"] as? String == "android" } })
  }

  @Test(arguments: cases) func replay(_ c: Case) throws {
    for (n, step) in c.steps.enumerated() {
      let input = try #require(step["input"] as? [String: Any]), expected = Self.resolve(step["expected"]) as? [String: Any]
      if let platform = input["platform"] as? String, platform != "ios" { continue }
      switch step["fn"] as! String {
      case "catalogue":
        var widgets: [String: Any] = [:]
        for (id, w) in CollectionsCatalogue.widgets.map({ ($0.id.rawValue, $0.widget) }) + [("pin:", CollectionsCatalogue.pin)] {
          widgets[id] = [
            "sizes": w.sizes.map(\.rawValue), "default": w.defaultSize.rawValue,
            "bands": w.sizes.filter { w.height($0) == .band }.map(\.rawValue),
            "removal": w.removal == .hide ? "hide" : "remove", "introduced": w.introduced == .shown ? "shown" : "hidden",
          ]
        }
        let got: [String: Any] = ["sections": CollectionsSection.allCases.map(\.rawValue), "widgets": widgets]
        #expect(same(got, expected), "\(c.id)")
      case "ids":
        let got: [Any] = (input["raw"] as! [String]).map { raw -> Any in
          switch CollectionsWidgetID(rawValue: raw) {
          case let .section(s)?: "section \(s.rawValue)"
          case let .pin(text)?: "pin \(text)"
          case nil: NSNull()
          }
        }
        #expect(same(got, expected?["ids"]), "\(c.id)")
      case "layoutOf":
        var settings = AppSettings()
        settings.libraryLayout = input["libraryLayout"] as? String
        settings.libraryLayoutOf = input["libraryLayoutOf"] as? String
        #expect(same(settings.libraryLayout(of: input["owner"] as! String), expected?["text"]), "\(c.id) step \(n)")
      case "layout":
        try layout(c, n, input, try #require(expected?["results"] as? [Any]))
      case "tileFit":
        func number(_ key: String) -> Double { (input[key] as! NSNumber).doubleValue }
        let rows = TileFit.rows(
          count: input["count"] as! Int, maxColumns: input["columns"] as! Int, maxRows: input["rows"] as! Int,
          width: number("width"), height: number("height"), gap: number("gap"), aspect: number("aspect"),
          stretch: input["stretch"] as! Bool, largest: (input["largest"] as? NSNumber)?.doubleValue)
        #expect(same(rows, expected?["rows"]), "\(c.id) step \(n)")
      default: Issue.record("no runner for \(step["fn"]!)")
      }
    }
  }

  private func layout(_ c: Case, _ n: Int, _ input: [String: Any], _ results: [Any]) throws {
    var pins = input["pins"] as! [String]
    var bar = Set((input["bar"] as! [String]).map { CollectionsSection(rawValue: $0)! })
    var notShown: Set<String> = []
    let hasSpaces = input["hasSpaces"] as! Bool
    var catalogue = CollectionsCatalogue.widgets
    for (k, entry) in catalogue.enumerated() where (input["introducedHidden"] as? [String] ?? []).contains(entry.id.rawValue) {
      catalogue[k].widget.introduced = .hidden
    }
    var layout = CollectionsLayout.read(input["text"] as? String, pins: pins, catalogue: catalogue)
    let ops = input["ops"] as! [[String: Any]]
    #expect(ops.count == results.count, "\(c.id)")
    for (k, (op, expected)) in zip(ops, results).enumerated() {
      let hidden = notShown
      let ctx = CollectionsContext(
        pins: pins, hasSpaces: hasSpaces, untouchedShown: CollectionsContext.shownBesideBar(bar), pinShown: { !hidden.contains($0) })
      func id() throws -> CollectionsWidgetID { try #require(CollectionsWidgetID(rawValue: op["id"] as! String)) }
      func drawn() -> [String] { layout.drawn(ctx).map { "\($0.id.rawValue):\($0.size.rawValue)" } }
      let pin = op["pin"] as? String
      var got: Any?
      switch op["op"] as! String {
      case "drawn": got = drawn()
      case "drawnCount": got = drawn().count
      case "drawnFirst": got = Array(drawn().prefix(op["count"] as! Int))
      case "drawnHas": got = drawn().contains(op["entry"] as! String)
      case "drawnHasPin": got = drawn().contains { $0.hasPrefix("pin:") }
      case "hiddenIds": got = layout.hiddenIds(ctx).map(\.rawValue)
      case "isNew": got = catalogue.map(\.id).filter(layout.isNew.contains).map(\.rawValue)
      case "touched": got = layout.touched
      case "rowPins": got = layout.rowPins(ctx)
      case "readable": got = layout.isReadable
      case "edited": got = layout.isEdited
      case "toStore": got = layout.toStore
      case "toStoreIsText": got = layout.toStore == layout.text
      case "text": got = layout.text
      case "stored": got = ["widgets": layout.grid.widgets.map { [$0.id, $0.size] }, "hidden": layout.grid.hidden, "touched": layout.touched]
      case "storedIds": got = layout.grid.widgets.map(\.id)
      case "storedHas": got = layout.grid.widgets.contains { $0.id == op["id"] as! String }
      case "packed":
        got = CollectionsLayout.pack(layout.drawn(ctx)).map {
          "\($0.id.rawValue) \($0.row),\($0.column) \($0.columns)x\($0.rows)\($0.isBand ? " band" : "")"
        }
      case "packedRows": got = CollectionsLayout.pack(layout.drawn(ctx)).map(\.row)
      case "roundTrips":
        let again = CollectionsLayout.read(layout.toStore, pins: pins)
        got = again.grid.widgets == layout.grid.widgets && again.grid.hidden == layout.grid.hidden && again.touched == layout.touched
      case "setBar": bar = Set((op["bar"] as! [String]).map { CollectionsSection(rawValue: $0)! })
      case "setPinsNotShown": notShown = Set(op["pins"] as! [String])
      case "hide": layout.hide(try id(), ctx)
      case "restore": layout.restore(try id(), ctx)
      case "resize": layout.resize(try id(), to: WidgetSize(rawValue: op["size"] as! String)!, ctx)
      case "move": layout.move(try id(), to: op["to"] as! Int, ctx)
      case "reset": layout.reset(catalogue: catalogue)
      case "place": layout.place(pin!, at: op["at"] as! Int, ctx)
      case "putBack":
        pins = layout.putBack(pin!, at: op["at"] as! Int, ctx)
        got = pins
      case "unpin":
        pins = layout.unpin(pin!, ctx)
        got = pins
      case "pin":
        if !pins.contains(pin!) { pins.append(pin!) }
        layout.pinned(
          pin!, CollectionsContext(pins: pins, hasSpaces: hasSpaces, untouchedShown: CollectionsContext.shownBesideBar(bar), pinShown: { !hidden.contains($0) }))
      default: Issue.record("no op \(op["op"]!)")
      }
      #expect(same(got, expected), "\(c.id) step \(n) op \(k) \(op["op"]!): \(String(describing: got))")
    }
  }

  /// JSON equality, where a missing value and null are the same.
  private func same(_ a: Any?, _ b: Any?) -> Bool {
    let x = a is NSNull ? nil : a, y = b is NSNull ? nil : b
    switch (x, y) {
    case (nil, nil): return true
    case let (x?, y?):
      guard JSONSerialization.isValidJSONObject([x]), JSONSerialization.isValidJSONObject([y]) else { return false }
      return (try? JSONSerialization.data(withJSONObject: [x], options: .sortedKeys)) == (try? JSONSerialization.data(withJSONObject: [y], options: .sortedKeys))
    default: return false
    }
  }
}
