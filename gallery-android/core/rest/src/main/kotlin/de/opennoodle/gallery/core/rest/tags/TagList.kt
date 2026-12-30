package de.opennoodle.gallery.core.rest.tags

import de.opennoodle.gallery.core.api.TagEntry
import de.opennoodle.gallery.core.rest.search.Fuzzy
import de.opennoodle.gallery.core.rest.search.ListMatch

/** The tags by level, each level by name (iOS `TagList`). */
class TagList(tags: List<TagEntry>) {
  private val entries: Map<String, TagEntry>
  val all: List<TagEntry>
  private val levels: Map<String?, List<TagEntry>>

  init {
    val entries = LinkedHashMap<String, TagEntry>()
    for (tag in tags) if (tag.value.isNotEmpty()) entries[tag.value] = tag
    // A level nobody listed, as an older server leaves out of somebody else's tags: it stands for the tags under it.
    val listed = entries.keys.toSet()
    for (tag in tags) {
      var above = tag.parent
      while (above != null && above !in listed) {
        entries[above] = TagEntry(above, (entries[above]?.ids.orEmpty() + tag.ids).distinct())
        above = TagEntry.parentOf(above)
      }
    }
    this.entries = entries
    all = entries.values.sortedBy { it.value }.sortedByFolded { it.value }
    levels = all.groupBy { it.parent }.mapValues { (_, level) -> level.sortedByFolded { it.name } }
  }

  val isEmpty: Boolean get() = all.isEmpty()

  operator fun get(path: String): TagEntry? = entries[path]

  /** The tags right under [path]; the first level without one. */
  fun level(path: String? = null): List<TagEntry> = levels[path].orEmpty()

  /** What the page of [path] lists for what is [typed]: its level, or every tag under it that matches by its whole path. */
  fun matching(typed: String, path: String? = null): List<TagEntry> {
    if (Fuzzy.isBlank(typed)) return level(path)
    return ListMatch.kept(if (path == null) all else all.filter { it.value.startsWith("$path/") }, typed) { listOf(it.value) }
  }

  /** Collections' few: those with the most photos first, by name where the server does not count. */
  fun top(most: Int): List<TagEntry> = level().sortedByDescending { it.count ?: 0 }.take(most)

  override fun equals(other: Any?) = other is TagList && other.all == all

  override fun hashCode() = all.hashCode()
}

private fun List<TagEntry>.sortedByFolded(name: (TagEntry) -> String): List<TagEntry> =
  map { it to Fuzzy.fold(name(it).trim()) }.sortedBy { it.second }.map { it.first }
