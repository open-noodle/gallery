package de.opennoodle.gallery.feature.library

import de.opennoodle.gallery.core.model.grid.WidgetSize

/**
 * The views of the Collections page's sections (#1425), one per section and size the catalogue offers. The app registers them
 * (`Registry.collectionsViews`), as it registers the shelves, so that this module never sees the features that draw them. A view draws
 * nothing where it has nothing to show, as a shelf does.
 */
class CollectionsViews {
  private val views = HashMap<Pair<CollectionsSection, WidgetSize>, LibraryShelf>()

  fun register(section: CollectionsSection, size: WidgetSize, view: LibraryShelf): CollectionsViews {
    views[section to size] = view
    return this
  }

  /** What draws [section] at [size]; null where nothing was registered. */
  fun view(section: CollectionsSection, size: WidgetSize): LibraryShelf? = views[section to size]

  /** These and then [other]'s, which win where both have one. */
  operator fun plus(other: CollectionsViews): CollectionsViews = CollectionsViews().also {
    it.views += views
    it.views += other.views
  }

  /** Each size the catalogue offers that has no view, in the catalogue's order: a section half-added. */
  fun missing(sections: List<CollectionsSection> = CollectionsCatalogue.sections): List<Pair<CollectionsSection, WidgetSize>> =
    sections.flatMap { section -> CollectionsCatalogue.widget(section).sizes.filter { view(section, it) == null }.map { section to it } }
}
