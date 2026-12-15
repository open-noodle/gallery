import CoreModel
import SwiftUI

/// The views of the Collections page's sections, one per section and size the catalogue offers. The app registers them
/// (`App/CollectionsWiring.swift`), as it registered the shelves before, so that this module never imports the features that
/// draw them. A size whose own view is not built yet is registered with the section's default view.
@MainActor public struct CollectionsViews {
  public typealias Draw = @MainActor () -> AnyView

  private var views: [CollectionsSection: [WidgetSize: Draw]] = [:]

  public init() {}

  public mutating func register(_ section: CollectionsSection, _ size: WidgetSize, _ draw: @escaping Draw) {
    views[section, default: [:]][size] = draw
  }

  /// What draws `section` at `size`; nil where nothing was registered.
  public func view(_ section: CollectionsSection, _ size: WidgetSize) -> Draw? { views[section]?[size] }

  /// Each size the catalogue offers that has no view, in the catalogue's order: a section half-added.
  public func missing(_ sections: [CollectionsSection] = CollectionsCatalogue.sections) -> [(CollectionsSection, WidgetSize)] {
    sections.flatMap { section in
      CollectionsCatalogue.widget(section).sizes.filter { view(section, $0) == nil }.map { (section, $0) }
    }
  }
}
