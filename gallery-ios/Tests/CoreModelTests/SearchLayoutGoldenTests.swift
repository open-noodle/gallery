import Foundation
import Testing
@testable import CoreModel

/// The Filters page's layout, as the code before the grid extraction (#1425) answered: `searchLayout` read, edited and
/// written for a set of stored texts, and where `GridGeometry` puts each widget, compared byte for byte with
/// `fixtures/search_layout_golden/`, recorded from that code. `GALLERY_RECORD_GOLDENS=1 swift test --filter
/// SearchLayoutGoldenTests` writes them again; only before a change that is meant to leave them as they are.
struct SearchLayoutGoldenTests {
  static let folder = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
    .deletingLastPathComponent().appendingPathComponent("fixtures/search_layout_golden")

  private let all: (SearchWidgetID) -> Bool = { _ in true }

  /// The stored texts: nothing stored, an edited layout, one with ids this app does not know, damaged text, another `v`.
  static let texts: [(name: String, text: String?)] = [
    ("nil", nil),
    ("edited", #"{"hidden":["camera"],"quick":["tags","people"],"v":1,"widgets":[{"id":"places","size":"large"},{"id":"people","size":"tile"},{"id":"favorites","size":"strip"},{"id":"when","size":"small"},{"id":"mediaType","size":"row"},{"id":"archived","size":"tile"},{"id":"rating","size":"strip"},{"id":"tags","size":"medium"},{"id":"text","size":"row"},{"id":"albums","size":"strip"},{"id":"untagged","size":"tile"}]}"#),
    ("unknown", #"{"v":1,"widgets":[{"id":"lens","size":"small"},{"id":"favorites","size":"tile"},{"id":"mood","size":"giant"},{"id":"people","size":"huge"},{"id":"archived","size":"tile"},{"id":"rating","size":"row"},{"id":"when","size":"small"}],"hidden":["weather","tags"],"quick":["lens","when","people"]}"#),
    ("damaged", #"{"v":1,"widgets":[{"id":"people""#),
    ("v2", #"{"v":2,"widgets":[{"id":"people","size":"tile"}],"hidden":[],"quick":[]}"#),
  ]

  /// What a layout says of itself after one step.
  private func state(_ layout: SearchLayout) -> [String: String] {
    [
      "text": layout.text,
      "toStore": layout.toStore ?? "<nil>",
      "drawn": layout.drawn(all).map { "\($0.id.rawValue):\($0.size.rawValue)" }.joined(separator: ","),
      "drawn2": layout.drawn { $0 != .camera && $0 != .people }.map { "\($0.id.rawValue):\($0.size.rawValue)" }.joined(separator: ","),
      "hidden": layout.hiddenIds(all).map(\.rawValue).joined(separator: ","),
      "quick": layout.quickDrawn(all).map(\.rawValue).joined(separator: ","),
      "isNew": layout.isNew.map(\.rawValue).sorted().joined(separator: ","),
      "isReadable": "\(layout.isReadable)",
      "isEdited": "\(layout.isEdited)",
      "packed": SearchLayout.pack(layout.drawn(all)).map { "\($0.id.rawValue) \($0.row),\($0.column) \($0.columns)x\($0.rows)" }
        .joined(separator: ";"),
    ]
  }

  /// Every edit the page makes, each from the layout as read.
  private func edits() -> [(String, (inout SearchLayout) -> Void)] {
    let gated: (SearchWidgetID) -> Bool = { $0 != .camera && $0 != .people }
    return [
      ("read", { _ in }),
      ("noop-inPackedOrder", { $0 = $0.inPackedOrder(self.all) }),
      ("noop-arrange", { $0.arrange($0.drawn(self.all), self.all) }),
      ("noop-moveEarlierFirst", { layout in
        if let first = layout.drawn(self.all).first { _ = layout.moveEarlier(first.id, self.all) }
      }),
      ("hide-camera", { $0.hide(.camera, self.all) }),
      ("hide-people", { $0.hide(.people, self.all) }),
      ("hide-gated", { $0.hide(.tags, gated) }),
      ("resize-tags-medium", { $0.resize(.tags, to: .medium, self.all) }),
      ("resize-people-large-2col", { $0.resize(.people, to: .large, columns: 2, self.all) }),
      ("move-places-0", { $0.move(.places, to: 0, self.all) }),
      ("move-favorites-5", { $0.move(.favorites, to: 5, self.all) }),
      ("move-gated", { $0.move(.favorites, to: 3, gated) }),
      ("move-8col", { $0.move(.untagged, to: 0, columns: 8, self.all) }),
      ("restore-camera", { $0.restore(.camera, self.all) }),
      ("hide-restore-people", { $0.hide(.people, self.all); $0.restore(.people, self.all) }),
      ("reset", { $0.reset() }),
      ("earlier-untagged", { _ = $0.moveEarlier(.untagged, self.all) }),
      ("later-people", { _ = $0.moveLater(.people, self.all) }),
      ("start-text", { _ = $0.moveToStart(.text, self.all) }),
      ("end-when", { _ = $0.moveToEnd(.when, self.all) }),
      ("arrange-reversed-sized", { layout in
        let order = layout.drawn(self.all).reversed().map { $0.id == .rating ? WidgetEntry($0.id, .tile) : $0 }
        layout.arrange(Array(order), self.all)
      }),
      ("quick-add-favorites", { _ = $0.addQuick(.favorites, self.all) }),
      ("quick-remove-when", { $0.removeQuick(.when) }),
      ("quick-move-places-0", { $0.moveQuick(.places, to: 0, self.all) }),
    ]
  }

  private func layouts() -> [String: [String: [String: String]]] {
    var out: [String: [String: [String: String]]] = [:]
    for (name, text) in Self.texts {
      var cases: [String: [String: String]] = [:]
      for (edit, apply) in edits() {
        var layout = SearchLayout.read(text)
        apply(&layout)
        var s = state(layout)
        // Read back: what the next launch sees.
        s["reread"] = SearchLayout.read(layout.toStore).text
        s["position-favorites"] = layout.position(of: .favorites, all).map { "\($0.index)/\($0.count)" } ?? "<nil>"
        s["nextSize-tags"] = layout.nextSize(of: .tags, all).rawValue
        cases[edit] = s
      }
      out[name] = cases
    }
    return out
  }

  /// Layouts to measure: the first run, every widget at its largest and at its smallest, and seeded random ones.
  private static func geometryLayouts() -> [(String, [WidgetEntry])] {
    var out: [(String, [WidgetEntry])] = [
      ("default", SearchWidget.defaultLayout),
      ("largest", SearchWidgetID.allCases.map { WidgetEntry($0, $0.descriptor.sizes.last!) }),
      ("smallest", SearchWidgetID.allCases.map { WidgetEntry($0, $0.descriptor.sizes.first!) }),
    ]
    for seed in [1, 7, 42] {
      var n = seed
      out.append(("seed\(seed)", SearchWidgetID.allCases.map { id -> WidgetEntry in
        let widget = id.descriptor
        n = (n &* 1_103_515_245 &+ 12_345) & 0x7FFF_FFFF
        return WidgetEntry(id, widget.sizes[n % widget.sizes.count])
      }))
    }
    return out
  }

  private func geometry() -> [String: [String: [String: [Double]]]] {
    // A phone's 358 pt at 4 columns, then wider at 8 and 12; two at accessibility sizes. Cells as `@ScaledMetric` gives them.
    let widths: [Int: Double] = [2: 358, 4: 358, 8: 734.5, 12: 1100]
    var out: [String: [String: [String: [Double]]]] = [:]
    for (name, entries) in Self.geometryLayouts() {
      for columns in [2, 4, 8, 12] {
        for cell in [57.0, 61.333333333333336] {
          let g = GridGeometry(width: widths[columns]!, columns: columns, cell: cell, gap: 9)
          var values: [String: [Double]] = [:]
          for p in SearchLayout.pack(entries, columns: columns) {
            let o = g.origin(p), s = g.size(p), c = g.centre(p)
            values["frame \(p.id.rawValue)"] = [o.x, o.y, s.x, s.y, c.x, c.y]
          }
          for lifted in Set([0, entries.count / 2, entries.count - 1]) {
            values["landed \(lifted)"] = g.landedCentres(entries, lifted: lifted).flatMap { [$0.x, $0.y] }
          }
          values["pitch"] = [g.pitchX, g.pitchY]
          out["\(name) \(columns) \(cell)", default: [:]] = ["values": values]
        }
      }
    }
    return out
  }

  private static func json(_ value: some Encodable) throws -> String {
    let encoder = JSONEncoder()
    encoder.outputFormatting = [.sortedKeys, .prettyPrinted, .withoutEscapingSlashes]
    return String(decoding: try encoder.encode(value), as: UTF8.self) + "\n"
  }

  private func check(_ file: String, _ now: String) throws {
    let url = Self.folder.appendingPathComponent(file)
    if ProcessInfo.processInfo.environment["GALLERY_RECORD_GOLDENS"] == "1" {
      try FileManager.default.createDirectory(at: Self.folder, withIntermediateDirectories: true)
      try now.write(to: url, atomically: true, encoding: .utf8)
      return
    }
    let recorded = try String(contentsOf: url, encoding: .utf8)
    #expect(now == recorded, "\(file) differs from what the code before the extraction answered")
    if now != recorded {
      // The first line that differs, to find it without a diff tool.
      let a = now.split(separator: "\n", omittingEmptySubsequences: false)
      let b = recorded.split(separator: "\n", omittingEmptySubsequences: false)
      if let at = zip(a, b).enumerated().first(where: { $0.element.0 != $0.element.1 })?.offset {
        Issue.record("line \(at + 1): now \(a[at]) recorded \(b[at])")
      }
    }
  }

  /// Given each stored text and each edit, then `text`, `toStore`, what is drawn and packed are what they were.
  @Test func searchLayoutReadsEditsAndWritesAsBefore() throws {
    try check("search_layout_texts.json", Self.json(layouts()))
  }

  /// Given layouts without bands at 2, 4, 8 and 12 columns, then every origin, size, centre and landed centre is what it was.
  @Test func gridGeometryIsAsBefore() throws {
    try check("grid_geometry.json", Self.json(geometry()))
  }
}
