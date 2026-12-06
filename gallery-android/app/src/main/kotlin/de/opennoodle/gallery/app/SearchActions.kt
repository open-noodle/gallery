package de.opennoodle.gallery.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import de.opennoodle.gallery.core.api.AssetAction
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.CollectionTarget
import de.opennoodle.gallery.core.api.SpaceTargets
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.api.spaceTargets
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.rest.search.AddsTo
import de.opennoodle.gallery.core.rest.search.GoToPage
import de.opennoodle.gallery.core.rest.search.SearchActOutcome
import de.opennoodle.gallery.core.rest.search.SearchActs
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchSpaces
import de.opennoodle.gallery.core.rest.search.SearchStart
import de.opennoodle.gallery.core.rest.search.SelectionActionEntry
import de.opennoodle.gallery.core.rest.search.TypingAction
import de.opennoodle.gallery.core.rest.search.TypingModel
import de.opennoodle.gallery.core.rest.search.TypingTarget
import de.opennoodle.gallery.core.rest.search.WidgetText
import de.opennoodle.gallery.core.rest.search.selection
import de.opennoodle.gallery.feature.actions.OfferedAction
import de.opennoodle.gallery.feature.actions.SelectionActions
import de.opennoodle.gallery.feature.actions.offeredNow
import de.opennoodle.gallery.feature.collections.pick.albumMessage
import de.opennoodle.gallery.feature.collections.pick.spaceMessage
import de.opennoodle.gallery.feature.search.PageSearch
import de.opennoodle.gallery.feature.search.ResultsIndex
import de.opennoodle.gallery.feature.search.SearchSession
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import kotlinx.coroutines.flow.first

// Acting from the search field (Android search spec 4.4, 4.5, 6.1, slice 21i; iOS `App/SearchActionsWiring.swift`): the selection's
// actions are its bar's, run as its bar runs them; the results actions and Go to are App's; adding to a named album or space and
// creating an album by a name go through the same ports the add-to picker uses. Entry points from elsewhere start a Library search.

/** The navigation's id of the page being drawn, for what registers itself by page. */
val LocalPageNumber = compositionLocalOf<Int?> { null }

/**
 * The selection of each page drawn with a selection bar, by page (4.5): what the search's typing offers and runs for the page it
 * searches, and the bar its chrome draws above the field. [searched] is the page whose bar the chrome draws now; that page's own goes.
 */
@Stable
class PageSelections {
  private val pages = mutableStateMapOf<Int, SelectionActions>()

  operator fun get(page: Int?): SelectionActions? = page?.let { pages[it] }

  fun put(page: Int, actions: SelectionActions) {
    pages[page] = actions
  }

  fun remove(page: Int, actions: SelectionActions) {
    if (pages[page] === actions) pages.remove(page)
  }

  var searched by mutableStateOf<Int?>(null)

  /** How many of [page]'s photos are selected. */
  fun count(page: Int?): Int = get(page)?.selection?.state?.value?.size ?: 0
}

/** A selection action as typing lists it: its bar's name, and a symbol App lends typing by name ([actionSymbol]). */
internal fun entryOf(offered: OfferedAction, strings: Strings) = SelectionActionEntry(
  offered.action.name, WidgetText.Verbatim(strings.get(offered.label)), actionSymbol(offered.action), offered.removes, needsServer = offered.offline,
)

/** The name typing knows a selection action's symbol by. */
internal fun actionSymbol(action: AssetAction) = "action:${action.name}"

/** Where the selection may go, as its bar says: nowhere without Add to; spaces only where all of it, or its own part, may go. */
internal fun addsOf(actions: SelectionActions?, core: AppCore): AddsTo {
  val offered = actions?.offeredNow().orEmpty()
  if (offered.none { it.action == AssetAction.AddTo && !it.offline }) return AddsTo.None
  val facts = actions?.selection?.state?.value?.facts.orEmpty()
  return if (spaceTargets(facts, core.viewer(), core.appSettings.state.value.spacePick) is SpaceTargets.Open) AddsTo.AlbumsAndSpaces else AddsTo.AlbumsOnly
}

/** Go to's pages (6.1). */
internal fun routeOf(page: GoToPage): Route = when (page) {
  GoToPage.Settings -> Route.Settings
  GoToPage.Trash -> Tab.Trash.route!!
  GoToPage.Backup -> Route.Backup
  GoToPage.Map -> Route.Map()
  GoToPage.People -> Route.People
  GoToPage.Places -> Route.Places
  GoToPage.Favorites -> Tab.Favorites.route!!
  GoToPage.Archive -> Tab.Archive.route!!
}

/** Going to a page ends the search, there and then (6.1). */
internal fun goTo(navigation: Navigation, page: GoToPage, policy: Policy): Navigation {
  val route = routeOf(page)
  if (!Registry.canOpen(route)) return navigation.search(null, policy)
  return navigation.search(null, policy).push(route)
}

/**
 * A search from elsewhere (4.5 "Entry points", D14): the Library on the Photos tab's first page, depth 0, in place of any search open,
 * the pages above it closed. Null where it opens nothing: read-only mode, or a person the Library can't take (said in a toast).
 */
fun searchLibrary(core: AppCore, navigation: Navigation, policy: Policy, start: SearchStart, spaces: SearchSpaces): Navigation? =
  PageSearch.library(navigation, policy, core.photos.state.value.view, core.session?.account?.userId?.toString(), start, spaces) {
    SearchSession.anchorOf(core.pageTimelines, it)
  }

/**
 * The selection bar's Search (4.5, 11.1 B2; iOS `searchWithSelection`), on every page with a selection bar: the search on the page
 * shown, or the Library's on the Photos tab where the page has no scope, as [start] (the dock's Search) decides; one already open stays.
 * Typing opens at once. The selection stays where the page's photos stay shown; a page left for the Library lets its own go.
 */
fun searchWithSelection(navigate: ((Navigation) -> Navigation) -> Unit, start: (Navigation) -> Navigation, typing: TypingModel): () -> Unit = {
  navigate { now -> if (now.searching) now else start(now) }
  typing.want()
}

/** The photos of [actions]' selection, those read; the rest are told as unread. */
private fun selected(actions: SelectionActions?): List<AssetRef> = actions?.selection?.state?.value?.facts.orEmpty().map { it.ref }

/** Wires typing's actions for the session's searches (21i). */
@Composable
fun WireSearchActions(core: AppCore, search: SearchSession, model: MainViewModel) {
  val strings by rememberUpdatedState(LocalStrings.current)
  val haptics by rememberUpdatedState(LocalHaptics.current)
  DisposableEffect(core, search, model) {
    val typing = search.typing
    val selections = core.pageSelections
    fun page() = search.at.value?.page
    fun actions() = selections[page()]
    fun policy() = Policy(readOnly = core.appSettings.state.value.readOnly)
    typing.selectionActions = { TypingAction.selection(actions()?.offeredNow().orEmpty().map { entryOf(it, strings) }) }
    typing.adds = { addsOf(actions(), core) }
    typing.runSelection = { id ->
      val bar = actions()
      AssetAction.entries.firstOrNull { it.name == id }?.let { bar?.run(it) }
      typing.finish()
    }
    typing.runs = mapOf(
      // Select all keeps typing: the panel then offers what to do with them.
      "selectAll" to {
        val shown = page()?.let(core.pageTimelines::shownOn)
        val snapshot = (shown?.state?.value as? TimelineState.Ready)?.snapshot
        if (snapshot != null && snapshot.size > 0) actions()?.selection?.set(snapshot, 0 until snapshot.size, true)
      },
      "slideshowResults" to {
        page()?.let(core.pageTimelines::scopeOf)?.let { scope -> core.viewer?.play(scope) }
        typing.finish()
      },
    )
    typing.open = { to ->
      typing.finish()
      model.navigate { goTo(it, to, policy()) }
    }
    typing.acts = SearchActs(
      photos = { target ->
        when (target) {
          is TypingTarget.Selection -> selected(actions())
          // Search results this phone has no row of are read from the answer that named them.
          is TypingTarget.Results -> search.model.value?.core?.all().orEmpty().mapNotNull { hit ->
            ResultsIndex.keyOf(hit)?.let { row -> RemoteId.parse(hit.id)?.let { AssetRef(row, it) } }
          }
        }
      },
      addToAlbum = { photos, id ->
        val album = RemoteId.parse(id)
        if (album == null) SearchActOutcome(strings.get(S.scaffold_body_error_occurred), false)
        else {
          val name = core.collections.albums.first().firstOrNull { it.id == album }?.name.orEmpty()
          val result = core.collections.add(CollectionTarget.Album(album), photos).await()
          SearchActOutcome(albumMessage(result, name, strings), result.isSuccess)
        }
      },
      addToSpace = { photos, id ->
        val space = RemoteId.parse(id)
        // A space takes the viewer's own photos only (`spaceTargets`), as the add-to picker sends them.
        val facts = actions()?.selection?.state?.value?.facts.orEmpty()
        val own = (spaceTargets(facts, core.viewer(), core.appSettings.state.value.spacePick) as? SpaceTargets.Open)?.assets?.map { it.ref.row }?.toSet()
        val going = if (own == null) photos else photos.filter { it.row in own }
        if (space == null || going.isEmpty()) SearchActOutcome(strings.get(S.errors_error_adding_assets_to_space), false)
        else {
          val result = core.collections.add(CollectionTarget.Space(space), going).await()
          SearchActOutcome(spaceMessage(result, going.size, false, strings), result.isSuccess)
        }
      },
      createAlbum = { photos, name ->
        val made = core.collections.start(
          CollectionChange.CreateAlbum(name, "", photos.mapNotNull { it.remote }, photos.filter { it.remote == null }.mapNotNull { it.device }),
        ).await()
        if (made.created == null) SearchActOutcome(strings.get(S.errors_failed_to_create_album), false)
        else SearchActOutcome(strings.get(S.search_album_created, "name" to name, "count" to photos.size), made.isSuccess)
      },
      ask = search::ask,
      say = { text ->
        haptics.play(Haptic.Confirm)
        search.say(text)
      },
      missing = { n -> strings.get(S.action_photos_gone, "count" to n) },
      done = { actions()?.selection?.clear() },
    )
    onDispose {
      typing.selectionActions = { emptyList() }
      typing.adds = { AddsTo.None }
      typing.runSelection = null
      typing.runs = emptyMap()
      typing.open = null
      typing.acts = SearchActs()
    }
  }
}
