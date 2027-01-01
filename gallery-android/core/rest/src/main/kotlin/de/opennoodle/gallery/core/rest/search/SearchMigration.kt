package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.core.api.SearchSettings

// What earlier versions stored of search, brought to what this one keeps.

/** Earlier versions' hidden sections, by `Section` name, as widget ids. `dateRange` was When's custom range, which When now holds. */
private fun oldSection(name: String): SearchWidgetId? = Section.entries.firstOrNull { it.name == name }?.let { section ->
  SearchWidgetId.entries.firstOrNull { it.descriptor.section == section }
}

/** Whether [migrated] has anything to do. */
val SearchSettings.needsMigration: Boolean get() = oldHidden.isNotEmpty() || oldRecent.isNotEmpty()

/**
 * Once: the sections an earlier version hid go into `searchLayout`'s Hidden, unless the user has arranged
 * the layout already, and the searches it remembered are erased. Then the old lists are empty, so it never runs again.
 */
fun SearchSettings.migrated(): SearchSettings {
  if (!needsMigration) return this
  val rest = copy(oldHidden = emptySet(), oldRecent = emptyMap())
  if (oldHidden.isEmpty() || searchLayout != null) return rest
  val layout = oldHidden.mapNotNull(::oldSection).distinct().fold(SearchLayout.read(null)) { layout, id -> layout.hide(id) { true } }
  return rest.copy(searchLayout = layout.toStore)
}
