package de.opennoodle.gallery.core.rest.search

// Acting from the field (Android search spec 4.4, 6.1; iOS 6.7.1, 6.10): the selection's actions in typing's order, the results
// actions and Go to, the photos an action or a picker works on, and the pickers that stand in for the list. Pure data: App says what
// the selection offers and runs what is chosen (21i). Ported from the iOS build's `CoreModel/Search/TypingActions.swift` and
// `FeatureSearch/TypingActions.swift`.

/** The photos an action works on: those selected, or every result when nothing is. */
sealed interface TypingTarget {
  val count: Int

  data class Selection(override val count: Int) : TypingTarget

  data class Results(override val count: Int) : TypingTarget

  /** So many results that loading them all is asked first (`search_add_all_ask`). */
  val asks: Boolean get() = this is Results && count > ASK_ABOVE

  companion object {
    /** "Add all" loads every result first; above this many it asks. */
    const val ASK_ABOVE = 5_000
  }
}

/** A picker, or the new album's name, standing in for the list, with the photos it is for. */
data class TypingSubpanel(val id: String, val target: TypingTarget) {
  companion object {
    /** "Add to album…": "‹ Add 12 photos to", New album…, the albums. */
    const val PICK_ALBUM = "pickAlbum"

    /** "Add to space…": the spaces the viewer may add to. */
    const val PICK_SPACE = "pickSpace"

    /** "Create album": the typed text is the name, "with N photos", Create. */
    const val CREATE_ALBUM = "createAlbum"

    val all = setOf(PICK_ALBUM, PICK_SPACE, CREATE_ALBUM)
  }
}

/**
 * One of the selection's actions as its bar offers it, for typing (App reads them off the selection bar). Role, read-only mode and
 * what the photos allow were already applied there: what is not offered is not here. [icon] is a symbol's name in `Icons.kt`.
 */
data class SelectionActionEntry(
  val id: String,
  val title: WidgetText,
  val icon: String,
  val isDestructive: Boolean = false,
  val needsServer: Boolean = true,
)

/** The album or space photos are added to. */
val SearchScope.addId: String?
  get() = when (this) {
    is SearchScope.Album -> album
    is SearchScope.Space -> space
    else -> null
  }

/** The ids of the selection's actions are their entries' after this. */
const val SELECTION_ACTION = "selection:"

/**
 * The selection's actions in typing's order (6.1): Add to album…, Create album and Add to space… where the selection may go there,
 * then the bar's own, Share first. Their ids are `selection:<id>`, which App runs.
 */
fun TypingAction.Companion.selection(offered: List<SelectionActionEntry>): List<TypingAction> {
  val ours = listOf(
    TypingAction(
      "addToAlbum", { TypingText.key("search_add_to_album") }, "PhotoAlbum", TypingAction.Target.Selection, keywords = listOf("album"),
      isOffered = { it.adds != AddsTo.None }, effect = TypingEffect.Subpanel(TypingSubpanel.PICK_ALBUM),
    ),
    TypingAction(
      "createAlbum", { TypingText.key("create_album") }, "AddCircle", TypingAction.Target.Selection, keywords = listOf("new album"),
      isOffered = { it.adds != AddsTo.None }, effect = TypingEffect.Subpanel(TypingSubpanel.CREATE_ALBUM),
    ),
    TypingAction(
      "addToSpace", { TypingText.key("search_add_to_space") }, "Spaces", TypingAction.Target.Selection, keywords = listOf("space"),
      isOffered = { c -> c.adds.hasSpaces && c.scopes.any { it.isSpace && c.canAdd(it) } },
      effect = TypingEffect.Subpanel(TypingSubpanel.PICK_SPACE),
    ),
  )
  val ordered = offered.filter { it.id == "share" } + offered.filter { it.id != "share" }
  return ours + ordered.map { entry ->
    TypingAction(
      "$SELECTION_ACTION${entry.id}", { TypingText.Plain(entry.title) }, entry.icon, TypingAction.Target.Selection,
      isDestructive = entry.isDestructive, needsServer = entry.needsServer,
    )
  }
}

/**
 * What typing offers with nothing selected (6.1): the results actions on the N results, then the pages to go to. Each is listed
 * greyed until App runs it. "Add all N to an album…" is the album picker on the results, and "New album from these N" the new
 * album's name on them (Android search spec 11.1 B3: runnable here, through the same hook as Create album); with no results there is
 * nothing to add, and both are greyed.
 */
val TypingAction.Companion.standard: List<TypingAction>
  get() = listOf(
    TypingAction("selectAll", { TypingText.Counted("search_select_all", it.total ?: 0) }, "SelectAll", TypingAction.Target.Results),
    TypingAction(
      "addAllToAlbum", { TypingText.Counted("search_add_all_to_album", it.total ?: 0) }, "PhotoAlbum", TypingAction.Target.Results,
      keywords = listOf("album"), isRunnable = { (it.total ?: 0) > 0 }, effect = TypingEffect.Subpanel(TypingSubpanel.PICK_ALBUM),
    ),
    TypingAction(
      "newAlbumFromResults", { TypingText.Counted("search_new_album_from", it.total ?: 0) }, "AddCircle", TypingAction.Target.Results,
      keywords = listOf("new album"), isRunnable = { (it.total ?: 0) > 0 }, effect = TypingEffect.Subpanel(TypingSubpanel.CREATE_ALBUM),
    ),
    TypingAction("slideshowResults", { TypingText.key("search_slideshow_of_these") }, "Slideshow", TypingAction.Target.Results),
  ) + listOf(
    GoToPage.Settings to "Settings", GoToPage.Trash to "Delete", GoToPage.Backup to "Backup", GoToPage.Map to "Map",
    GoToPage.People to "Person", GoToPage.Places to "LocationOn", GoToPage.Favorites to "Favorite", GoToPage.Archive to "Archive",
  ).map { (page, icon) ->
    TypingAction("go:${page.wire}", { TypingText.key(page.wire) }, icon, TypingAction.Target.None, effect = TypingEffect.Open(page))
  }
