package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Page
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.SearchAnchor
import de.opennoodle.gallery.core.model.SearchAt
import de.opennoodle.gallery.core.model.SearchStopAt
import de.opennoodle.gallery.core.model.Tab
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

// Albums and spaces are where a search looks, never a filter (`SearchMoves.swift`): opening
// one moves the search there with its filters, and Back brings it back. Each scope takes people in its own words, so they are
// translated on the way; what a scope cannot take is dropped, said so, and comes back on the way back.

/** What moving people needs to know about the viewer's spaces: the ones the timeline shows; null while their list is not read. */
data class SearchSpaces(val timeline: Set<String>? = null)

/** Who a person is, whatever the words of the scope they were chosen in. */
private sealed interface Who {
  /** The viewer's own person, by their profile id. */
  data class Own(val id: String) : Who

  /** A space's person, by their id, and their space when it is known. */
  data class InSpace(val id: String, val space: String?) : Who
}

const val PERSON_TOKEN = "person:"
const val SPACE_PERSON_TOKEN = "space-person:"
private const val USER_PERSON = "user-person"
private const val SPACE_PERSON = "space-person"

private fun PersonPick.who(from: SearchScope?): Who {
  val fromSpace = when (from) {
    is SearchScope.Space -> from.space
    is SearchScope.SpacePerson -> from.space
    else -> null
  }
  if (profileId != null) return if (profileType == SPACE_PERSON) Who.InSpace(profileId, profileSpaceId ?: fromSpace) else Who.Own(profileId)
  if (filterId.startsWith(SPACE_PERSON_TOKEN)) return Who.InSpace(filterId.removePrefix(SPACE_PERSON_TOKEN), null)
  if (filterId.startsWith(PERSON_TOKEN)) return Who.Own(filterId.removePrefix(PERSON_TOKEN))
  // A bare id is a space's person inside a space, and the viewer's own anywhere else.
  return if (fromSpace != null) Who.InSpace(filterId, fromSpace) else Who.Own(filterId)
}

/**
 * This person as [to] takes them, or null where the server would find nothing for them. [from] is the scope they
 * were chosen in, which says who a person without a profile is.
 * - A space takes the bare ids of its own people, and nobody else: which space person one's own person is can't be told.
 * - An album takes one's own people by bare id, as its option lists name them, and a space's person as a `space-person:` token,
 *   which it resolves while browsing, and in a text search only when that space is shown in the timeline.
 * - The Library, a place, a tag, Videos and Favorites take `person:` tokens, or bare ids from a viewer with no timeline spaces; a space's
 *   person only when that space is shown in the timeline.
 * - The owner's own pages (a person, Archive, Recently added, Recently taken) take bare ids of their own people, and no space's.
 */
fun PersonPick.moved(from: SearchScope?, to: SearchScope, isQuery: Boolean, spaces: SearchSpaces): PersonPick? {
  val who = who(from)
  fun shown(space: String?) = space != null && spaces.timeline?.contains(space) == true
  val id: String? = when (to) {
    is SearchScope.Space, is SearchScope.SpacePerson -> {
      val space = if (to is SearchScope.Space) to.space else (to as SearchScope.SpacePerson).space
      (who as? Who.InSpace)?.takeIf { it.space == space }?.id
    }
    is SearchScope.Album, is SearchScope.SpaceAlbum -> when (who) {
      is Who.Own -> who.id
      is Who.InSpace -> if (!isQuery || shown(who.space)) SPACE_PERSON_TOKEN + who.id else null
    }
    is SearchScope.Photos, is SearchScope.Place, is SearchScope.Tag, SearchScope.Videos, SearchScope.Favorites -> when (who) {
      is Who.Own -> if (spaces.timeline?.isEmpty() == true) who.id else PERSON_TOKEN + who.id
      is Who.InSpace -> if (shown(who.space)) SPACE_PERSON_TOKEN + who.id else null
    }
    is SearchScope.PersonalPerson, is SearchScope.Archive, is SearchScope.RecentlyAdded, is SearchScope.RecentlyTaken -> (who as? Who.Own)?.id
  }
  if (id == null) return null
  if (id == filterId) return this
  return when (who) {
    is Who.Own -> copy(filterId = id, profileId = profileId ?: who.id, profileType = profileType ?: USER_PERSON)
    is Who.InSpace -> copy(filterId = id, profileId = profileId ?: who.id, profileType = profileType ?: SPACE_PERSON, profileSpaceId = profileSpaceId ?: who.space)
  }
}

/** The same person, whatever the words. */
fun PersonPick.isSame(other: PersonPick): Boolean {
  if (filterId == other.filterId) return true
  val a = profileId ?: return false
  val b = other.profileId ?: return false
  return a == b && (profileType == SPACE_PERSON) == (other.profileType == SPACE_PERSON)
}

/**
 * What [to] keeps of these filters, and what it drops: the people it can't take, and what the scope itself fixes (the album filter
 * inside an album), unless [keepsFixed], as on the way back, where a fixed filter is only left unsent.
 */
fun Filters.moved(from: SearchScope?, to: SearchScope, isQuery: Boolean, spaces: SearchSpaces, keepsFixed: Boolean = false): FiltersMove {
  val kept = mutableListOf<PersonPick>()
  val lost = mutableListOf<PersonPick>()
  for (person in people) {
    val now = person.moved(from, to, isQuery, spaces)
    if (now == null) lost += person else if (kept.none { it.filterId == now.filterId }) kept += now
  }
  var keep = copy(people = kept)
  var dropped = Filters(people = lost)
  if (!to.offersSharedFavorites && favorites == FavoritesFilter.Shared) {
    keep = keep.favorites(FavoritesFilter.Mine)
    dropped = dropped.favorites(FavoritesFilter.Shared)
  }
  if (keepsFixed) return FiltersMove(keep, dropped)
  for (section in to.fixed) {
    when (section) {
      Section.Albums -> { dropped = dropped.copy(album = album); keep = keep.copy(album = AlbumFilter.Any) }
      Section.Places -> { dropped = dropped.copy(place = place); keep = keep.copy(place = null) }
      Section.Tags -> { dropped = dropped.copy(tags = tags, untagged = untagged); keep = keep.copy(tags = emptyList(), untagged = false) }
      Section.Favorites -> { dropped = dropped.favorites(favorites); keep = keep.favorites(FavoritesFilter.All) }
      Section.Archived -> { dropped = dropped.copy(archivedOnly = archivedOnly); keep = keep.copy(archivedOnly = false) }
      Section.MediaType -> { dropped = dropped.copy(media = media); keep = keep.copy(media = MediaFilter.All) }
      else -> Unit
    }
  }
  return FiltersMove(keep, dropped)
}

/**
 * What was dropped on the way out to [from] comes back: the people who are not here again, and each fixed filter nothing has replaced.
 * Shared favorites come back over the viewer's own they became there, unless those were turned off since.
 */
fun Filters.restore(dropped: Filters, from: SearchScope): Filters = copy(
  people = people + dropped.people.filter { gone -> people.none { it.isSame(gone) } },
  album = if (album == AlbumFilter.Any) dropped.album else album,
  place = place ?: dropped.place,
  tags = if (tags.isEmpty() && !untagged) dropped.tags else tags,
  untagged = if (tags.isEmpty() && !untagged) dropped.untagged else untagged,
  archivedOnly = archivedOnly || dropped.archivedOnly,
  media = if (media == MediaFilter.All) dropped.media else media,
).let { back ->
  val isOpen = Section.Favorites !in from.fixed
  val choice = when {
    favorites == FavoritesFilter.All -> if (isOpen) FavoritesFilter.All else dropped.favorites
    favorites == FavoritesFilter.Mine && isOpen && dropped.favorites == FavoritesFilter.Shared -> FavoritesFilter.Shared
    else -> favorites
  }
  // Archived only was chosen after them.
  back.favorites(if (choice == FavoritesFilter.Shared && back.archivedOnly) FavoritesFilter.Mine else choice)
}

/** An album or a space: the field shows where it searches, as a pill. */
val SearchScope.hasScopeControl: Boolean
  get() = this is SearchScope.Album || this is SearchScope.SpaceAlbum || this is SearchScope.Space

/** A page the search moved on from (iOS `SearchStop`), as search reads it. [pages]: another tab's stack, kept for "Back to …". */
data class SearchStop(
  val tab: Tab,
  val depth: Int,
  val page: Int,
  val scope: SearchScope,
  val anchor: SearchAnchor? = null,
  val dropped: Filters = Filters(),
  val pages: List<Page> = emptyList(),
)

/** A move's result: the search, and what it dropped. */
data class SearchMove(val search: SearchStack, val dropped: Filters = Filters())

/**
 * The open search with its way back (iOS `SearchSession` with its `trail`), as search reads [SearchAt]: on [tab]'s page [page] at
 * [depth], searching [scope] for [state]; [anchor] is where the page's grid stood before. The moves are iOS's, one for one.
 */
data class SearchStack(
  val tab: Tab,
  val depth: Int,
  val page: Int,
  val scope: SearchScope,
  val state: SearchState = SearchState(),
  val anchor: SearchAnchor? = null,
  val trail: List<SearchStop> = emptyList(),
) {
  /** The stop Back returns to: the page under this one in its tab. Null: Back ends the search. */
  val backStop: SearchStop? get() = trail.lastOrNull()?.takeIf { it.tab == tab && it.depth < depth }

  /** A page with [to] was put on top of this one ([pages]: the stack of the tab left, when it is another): the search moves there. */
  fun move(to: SearchScope, tab: Tab, depth: Int, page: Int, spaces: SearchSpaces, anchor: SearchAnchor? = null, pages: List<Page> = emptyList()): SearchMove {
    val moved = state.filters.moved(scope, to, state.isQueryMode, spaces)
    val stop = SearchStop(this.tab, this.depth, this.page, scope, this.anchor, moved.dropped, pages)
    return SearchMove(SearchStack(tab, depth, page, to, state.copy(filters = moved.kept), anchor, trail + stop), moved.dropped)
  }

  /** Back to the last stop. Gives what the stop's scope cannot take of what was added since. */
  fun back(spaces: SearchSpaces): SearchMove {
    val stop = trail.lastOrNull() ?: return SearchMove(this)
    val moved = state.filters.moved(scope, stop.scope, state.isQueryMode, spaces, keepsFixed = true)
    val filters = moved.kept.restore(stop.dropped, from = scope)
    return SearchMove(SearchStack(stop.tab, stop.depth, stop.page, stop.scope, state.copy(filters = filters), stop.anchor, trail.dropLast(1)), moved.dropped)
  }

  /** Back as far as the stop at [depth] of this tab, or as far as the way back goes. Gives the people dropped going back. */
  fun back(depth: Int, spaces: SearchSpaces): SearchMove {
    var now = this
    var dropped = Filters()
    while (now.depth > depth && now.backStop != null) {
      val step = now.back(spaces)
      now = step.search
      dropped = dropped.copy(people = dropped.people + step.dropped.people.filter { p -> dropped.people.none { it.isSame(p) } })
    }
    return SearchMove(now, dropped)
  }

  /**
   * "Library": the Photos tab's own page, at depth 0, searching [scope], where its grid stands at [anchor]. In the Photos tab the
   * search goes back through the pages it moved through, and the pages over the Library are gone; from another tab, that tab's page
   * ([pages], its stack) is the way back.
   */
  fun library(scope: SearchScope, page: Int, anchor: SearchAnchor?, spaces: SearchSpaces, pages: List<Page> = emptyList()): SearchMove {
    if (tab != Tab.Photos) return move(scope, Tab.Photos, 0, page, spaces, anchor, pages)
    val back = back(0, spaces)
    val now = back.search
    if (now.depth == 0) return back
    val moved = now.state.filters.moved(now.scope, scope, now.state.isQueryMode, spaces)
    return SearchMove(
      now.copy(depth = 0, page = page, scope = scope, state = now.state.copy(filters = moved.kept), anchor = anchor),
      back.dropped.copy(people = back.dropped.people + moved.dropped.people),
    )
  }

  /** As the navigation keeps it. */
  fun toAt(): SearchAt = SearchAt(
    tab, depth, page, SearchJson.encode(scope), SearchJson.encode(state), anchor,
    trail.map { SearchStopAt(it.tab, it.depth, it.page, SearchJson.encode(it.scope), it.anchor, SearchJson.encode(it.dropped), it.pages) },
  )

  companion object {
    /** [at] as search reads it. Null: a scope this version cannot read, here or on the way back, which drops the search. */
    fun of(at: SearchAt): SearchStack? {
      val scope = SearchJson.scope(at.scope) ?: return null
      val trail = at.trail.map { stop ->
        SearchStop(stop.tab, stop.depth, stop.page, SearchJson.scope(stop.scope) ?: return null, stop.anchor, SearchJson.filters(stop.dropped), stop.pages)
      }
      return SearchStack(at.tab, at.depth, at.page, scope, SearchJson.state(at.state), at.anchor, trail)
    }
  }
}

/** The search's own words in the navigation: scopes, searches and filters as JSON, read leniently but for a scope. */
object SearchJson {
  private val json = Json { ignoreUnknownKeys = true }

  fun encode(scope: SearchScope): String = json.encodeToString(SearchScope.serializer(), scope)

  fun encode(state: SearchState): String = if (state.isEmpty) "" else json.encodeToString(SearchState.serializer(), state)

  fun encode(filters: Filters): String = if (filters.isEmpty) "" else json.encodeToString(Filters.serializer(), filters)

  /** Null: a scope this version cannot read. */
  fun scope(text: String): SearchScope? = read(text, SearchScope.serializer())

  fun state(text: String): SearchState = if (text.isEmpty()) SearchState() else read(text, SearchState.serializer()) ?: SearchState()

  fun filters(text: String): Filters = if (text.isEmpty()) Filters() else read(text, Filters.serializer()) ?: Filters()

  private fun <T> read(text: String, serializer: KSerializer<T>): T? = try {
    json.decodeFromString(serializer, text)
  } catch (_: SerializationException) {
    null
  } catch (_: IllegalArgumentException) {
    null
  }
}

/** What the navigation's change did to the search: where it is now, and what it dropped going there. */
class SearchMoved(val navigation: Navigation, val dropped: Filters, val into: SearchScope)

/**
 * The search follows the pages (iOS `ShellModel.followPaths`, `searchInLibrary`, `searchBack`). The navigation itself ends
 * a search whose page is covered or leaves; these take it along instead where search says so.
 */
object SearchMoves {
  /**
   * [after] is what a change made of [before]. A page with a scope ([scopeOf]) pushed over the search's page takes the search there;
   * a page the search moved to, left, brings it back to the page under it. Null: [after] stands as it is.
   */
  fun follow(before: Navigation, after: Navigation, scopeOf: (Route) -> SearchScope?, spaces: SearchSpaces): SearchMoved? {
    val at = before.search ?: return null
    if (after.search != null || after.tab != at.tab || before.tab != at.tab) return null
    val stack = SearchStack.of(at) ?: return null
    val pushed = after.pages.size == at.depth + 1 && before.pages.size == at.depth && before.topPage == at.page && after.pages.dropLast(1) == before.pages
    if (pushed) {
      val top = after.pages.last()
      val scope = scopeOf(top.route) ?: return null
      val move = stack.move(scope, at.tab, after.pages.size, top.id, spaces)
      return SearchMoved(after.copy(search = move.search.toAt()), move.dropped, scope)
    }
    val popped = after.pages.size < at.depth && after.pages == before.pages.take(after.pages.size) && stack.backStop != null
    if (!popped) return null
    val back = stack.back(after.pages.size, spaces)
    if (back.search.depth != after.pages.size || back.search.page != after.topPage) return null
    return SearchMoved(after.copy(search = back.search.toAt()), back.dropped, back.search.scope)
  }

  /**
   * "Library" in typing's `/` list: the Library searched with the filters, as [scope], its grid at [anchor]. In the Photos tab its
   * pages close back to it; from another tab, the search goes to the Photos tab and keeps that tab's pages for "Back to …".
   */
  fun library(now: Navigation, scope: SearchScope, anchor: SearchAnchor?, spaces: SearchSpaces): SearchMoved? {
    val at = now.search ?: return null
    val stack = SearchStack.of(at) ?: return null
    val root = Page.rootOf(Tab.Photos)
    val kept = if (at.tab == Tab.Photos) emptyList() else now.pages
    val move = stack.library(scope, root, anchor, spaces, kept)
    return SearchMoved(now.copy(tab = Tab.Photos, pages = emptyList(), search = move.search.toAt()), move.dropped, scope)
  }

  /** "Back to …": the page the search moved on from. In the same tab that is Back; in another tab, its pages as they were kept. */
  fun back(now: Navigation, scopeOf: (Route) -> SearchScope?, spaces: SearchSpaces): SearchMoved? {
    val at = now.search ?: return null
    val stack = SearchStack.of(at) ?: return null
    val stop = stack.trail.lastOrNull() ?: return null
    if (stack.backStop != null) {
      val left = now.pages.getOrNull(stop.depth) ?: return null
      return follow(now, now.leave(left.id), scopeOf, spaces)
    }
    if (stop.pages.size != stop.depth) return null
    val back = stack.back(spaces)
    return SearchMoved(now.copy(tab = stop.tab, pages = stop.pages, search = back.search.toAt()), back.dropped, back.search.scope)
  }
}
