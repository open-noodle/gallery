package de.opennoodle.gallery.feature.widget

import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.ui.design.strings.S

/** A door of the Quick actions widget: [link] is a deep link without its scheme, as the shelf's are. */
data class QuickItem(val id: String, val title: WidgetText, val link: String)

/** The widget at one size: four [tiles], and at the medium size a search [field] above them. */
data class QuickPlan(val tiles: List<QuickItem>, val field: QuickItem? = null)

/**
 * One of the app's shortcuts (long-press the icon): [type] `search`, `space`, `backup` or `memories`, which is also its id, so that a copy
 * pinned to the home screen follows what it names. [link] is a deep link without its scheme; `backup?now=1` starts a run as well.
 */
data class AppShortcut(val type: String, val title: WidgetText, val link: String, val subtitle: WidgetText? = null)

/**
 * The Quick actions widget (`specs/2026-12-15-native-widgets-design.md`, "8. Quick actions") and the app's shortcuts ("Android app
 * shortcuts"), as the shared fixtures (`fixtures/widgets/quick.json`) describe them.
 */
object QuickPlanner {
  const val SEARCH = "search"
  const val SPACES = "spaces"
  const val SPACE = "space"
  const val BACKUP = "backup"
  const val MEMORIES = "memories"

  /** Search, Spaces, Back up and Memories; at the medium size a search field above them. Any other size draws as the small one. */
  fun plan(family: String): QuickPlan {
    val tiles = listOf(
      QuickItem(SEARCH, WidgetText.of(S.search), "search"),
      QuickItem(SPACES, WidgetText.of(S.spaces), "spaces"),
      QuickItem(BACKUP, WidgetText.of(S.widget_backup_tile), "backup"),
      QuickItem(MEMORIES, WidgetText.of(S.memories), "memory"),
    )
    return if (family == WidgetRefresher.MEDIUM) QuickPlan(tiles, QuickItem(SEARCH, WidgetText.of(S.search_your_photos), "search")) else QuickPlan(tiles)
  }

  /**
   * Search, the Space with the most new photos, Back up now and On this day, in that order. The Space is a listed one with facts and
   * the most new photos above none, one never opened not counted (all of it is new to them); a tie goes to the latest activity (none
   * last), then the name ignoring case, then the id. Without such a Space, or on a shelf this version cannot read, no Space item;
   * signed out, or before the first shelf, none at all.
   */
  fun shortcuts(contents: ShelfContents): List<AppShortcut> {
    if (contents == ShelfContents.SignedOut) return emptyList()
    val shelf = (contents as? ShelfContents.Ready)?.shelf
    val busiest = shelf?.collections.orEmpty().filter { it.family == ShelfCollection.SPACE }.mapNotNull { collection ->
      val id = (collection.source as? WidgetSource.Space)?.id ?: return@mapNotNull null
      val facts = shelf?.facts?.get(collection.identity) ?: return@mapNotNull null
      val count = facts.newCount?.takeIf { it > 0 && facts.neverOpened != true } ?: return@mapNotNull null
      Busy(id, facts.name ?: collection.name, count, facts.lastActivityAt)
    }.sortedWith(
      compareByDescending<Busy> { it.count }.thenBy { it.lastActivityAt == null }.thenByDescending { it.lastActivityAt ?: 0 }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { "${it.id}" },
    ).firstOrNull()
    return listOfNotNull(
      AppShortcut(SEARCH, WidgetText.of(S.search), "search"),
      busiest?.let { AppShortcut(SPACE, WidgetText.said(it.name), "space?id=${it.id}", WidgetText.of(S.widget_quick_space_new, "count" to it.count)) },
      AppShortcut(BACKUP, WidgetText.of(S.widget_backup_now), "backup?now=1"),
      AppShortcut(MEMORIES, WidgetText.of(S.widget_on_this_day), "memory"),
    )
  }

  private class Busy(val id: RemoteId, val name: String, val count: Int, val lastActivityAt: Long?)
}
