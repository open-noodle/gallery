import CoreModel
import Foundation
import SwiftUI
import Testing
@testable import FeatureLibrary

/// The views of the Collections page's widgets, by section and size, as the app registers them (`App/CollectionsWiring.swift`):
/// the spec's "Adding a section later", step 2. A section half-added (no view for a size it offers) fails here.
@MainActor struct CollectionsViewsTests {
  /// `register(.section, .size, …)` as the app writes them, read from its source: the app target is not built by `swift test`.
  private static func registered() throws -> Set<String> {
    let file = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
      .appendingPathComponent("App/CollectionsWiring.swift")
    let source = try String(contentsOf: file, encoding: .utf8)
    let pattern = try NSRegularExpression(pattern: #"\.register\(\.(\w+), \.(\w+)"#)
    let matches = pattern.matches(in: source, range: NSRange(source.startIndex..., in: source))
    return Set(matches.map { m in
      let s = Range(m.range(at: 1), in: source).map { String(source[$0]) } ?? ""
      let z = Range(m.range(at: 2), in: source).map { String(source[$0]) } ?? ""
      return "\(s).\(z)"
    })
  }

  /// Given the catalogue, then the app registers a view for every section at every size it offers (sizes not built yet draw
  /// the default view, but are registered), and nothing the catalogue does not offer.
  @Test func theAppRegistersAViewForEverySectionAtEverySize() throws {
    let offered = Set(CollectionsCatalogue.sections.flatMap { section in
      CollectionsCatalogue.widget(section).sizes.map { "\(section.rawValue).\($0.rawValue)" }
    })
    let registered = try Self.registered()
    #expect(offered.subtracting(registered).sorted() == [], "offered without a view")
    #expect(registered.subtracting(offered).sorted() == [], "a view for a size the catalogue does not offer")
  }

  /// Given the catalogue, then every size other than a section's default is drawn by a view of its own: none is registered
  /// with the closure its default size uses (the stand-in slice 3 left for the sizes not built yet).
  @Test func everyOtherSizeHasAViewOfItsOwn() throws {
    let file = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
      .appendingPathComponent("App/CollectionsWiring.swift")
    let source = try String(contentsOf: file, encoding: .utf8)
    // `register(.section, .size, name)`: a size drawn by a closure kept in a constant. Inline closures are a view of their own.
    let pattern = try NSRegularExpression(pattern: #"\.register\(\.(\w+), \.(\w+), (\w+)\)"#)
    var byName: [String: [String: String]] = [:]
    for m in pattern.matches(in: source, range: NSRange(source.startIndex..., in: source)) {
      let part = { (i: Int) in Range(m.range(at: i), in: source).map { String(source[$0]) } ?? "" }
      byName[part(1), default: [:]][part(2)] = part(3)
    }
    var sharing: [String] = []
    for section in CollectionsCatalogue.sections {
      let widget = CollectionsCatalogue.widget(section), names = byName[section.rawValue] ?? [:]
      guard let standard = names[widget.defaultSize.rawValue] else { continue }
      for size in widget.sizes where size != widget.defaultSize && names[size.rawValue] == standard {
        sharing.append("\(section.rawValue).\(size.rawValue)")
      }
    }
    #expect(sharing == [], "drawn by the default size's view")
  }

  /// Given views for some sizes, then `missing` names each offered size without one, in the catalogue's order.
  @Test func aSizeWithoutAViewIsMissing() {
    var views = CollectionsViews()
    for section in CollectionsCatalogue.sections where section != .places {
      for size in CollectionsCatalogue.widget(section).sizes { views.register(section, size) { AnyView(EmptyView()) } }
    }
    views.register(.places, .medium) { AnyView(EmptyView()) }
    #expect(views.missing().map { "\($0.0.rawValue).\($0.1.rawValue)" } == ["places.small", "places.large", "places.xlarge"])
    for size in [WidgetSize.small, .large, .xlarge] { views.register(.places, size) { AnyView(EmptyView()) } }
    #expect(views.missing().isEmpty)
  }

  /// Given a registered view, then a section's entry finds it at the size it is drawn at; another size does not.
  @Test func anEntryFindsTheViewOfItsSize() {
    var views = CollectionsViews()
    var drawn: [String] = []
    views.register(.albums, .medium) { drawn.append("medium"); return AnyView(EmptyView()) }
    views.register(.albums, .small) { drawn.append("small"); return AnyView(EmptyView()) }
    _ = views.view(.albums, .small)?()
    _ = views.view(.albums, .medium)?()
    #expect(drawn == ["small", "medium"])
    #expect(views.view(.albums, .large) == nil)
    #expect(views.view(.people, .medium) == nil)
  }
}
