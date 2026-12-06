package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.core.api.SearchSettings
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Recent searches (Android search spec 4.4, D10; iOS 6.7): the last ten, each a whole combination of filters and a text, in one list
// for every page, and the albums and spaces opened last, which typing offers before anything is typed. Kept per user in
// `SearchSettings.recent`, in `SearchState`'s own kotlinx JSON (11.2: the two apps share the shape of the list, not its values).
// Ported from the iOS build's `SearchRecents.swift`.

/** One search as it is remembered: its filters and its text, never its scope or its order. */
@Serializable
data class SearchRecent(val filters: Filters = Filters(), val query: Query = Query.None) {
  val isEmpty: Boolean get() = filters.isEmpty && query == Query.None

  companion object {
    /** A similar photo is not kept: it would need its photo, and it brought only "photos only" along, which goes with it. */
    fun of(state: SearchState): SearchRecent {
      val kept = if (state.query is Query.SimilarTo) state.clearQuery() else state
      return SearchRecent(kept.filters, kept.query)
    }
  }
}

/** [searches] newest first, at most [MOST]; [opened] albums, spaces and space albums, newest first, at most [MOST_OPENED]. */
data class SearchRecents(val searches: List<SearchRecent> = emptyList(), val opened: List<SearchScope> = emptyList()) {
  /** A search that has a filter or a text. The same filters and text again are the same recent, moved to the top. */
  fun record(state: SearchState): SearchRecents {
    val recent = SearchRecent.of(state)
    if (recent.isEmpty) return this
    return copy(searches = (listOf(recent) + searches.filter { it != recent }).take(MOST))
  }

  /**
   * The session on [was] with [state] ended ([now] null) or went to the page [now]: a search is recorded when it ends or moves to
   * another scope. Changing it on its page records nothing, and opening a photo does not end it. A page is the same page whatever
   * name it was opened by.
   */
  fun follow(was: SearchScope, state: SearchState, now: SearchScope?): SearchRecents = if (now == null || !now.samePage(was)) record(state) else this

  fun clear() = copy(searches = emptyList())

  /** Every search whose text is [text]: a recent removed by hand. */
  fun forget(text: String) = copy(searches = searches.filter { (it.query as? Query.Text)?.text != text })

  /** The texts searched for, newest first: what typing shows until it shows whole recents. */
  val texts: List<String> get() = searches.mapNotNull { (it.query as? Query.Text)?.text }

  /** An album, a space or a space album was opened; other pages are not kept. The same page by another name is the same page. */
  fun opened(scope: SearchScope): SearchRecents {
    val key = key(scope) ?: return this
    return copy(opened = (listOf(scope) + opened.filter { key(it) != key }).take(MOST_OPENED))
  }

  fun toJson(): JsonElement = buildJsonObject {
    put("searches", JsonArray(searches.map { json.encodeToJsonElement(SearchRecent.serializer(), it) }))
    put("opened", JsonArray(opened.map { json.encodeToJsonElement(SearchScope.serializer(), it) }))
  }

  companion object {
    const val MOST = 10

    /** Kept of the opened ones; typing shows two. */
    const val MOST_OPENED = 8

    private val json = Json { ignoreUnknownKeys = true }

    private fun key(scope: SearchScope): Pair<String, String>? = when (scope) {
      is SearchScope.Album -> "album" to scope.album
      is SearchScope.SpaceAlbum -> "spaceAlbum" to scope.album
      is SearchScope.Space -> "space" to scope.space
      else -> null
    }

    /**
     * Nothing, or what cannot be read, is no recents. Each item is read on its own: one this version cannot read is left out, and so
     * is one with nothing left, never the whole list. A list of texts (what earlier versions kept) is searches of those texts alone.
     */
    fun read(element: JsonElement?): SearchRecents = when (element) {
      is JsonArray -> SearchRecents(
        element.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim()?.takeIf(String::isNotEmpty) }
          .distinct().map { SearchRecent(query = Query.Text(it)) }.take(MOST),
      )
      is JsonObject -> SearchRecents(
        (element["searches"] as? JsonArray).orEmpty().mapNotNull { item ->
          runCatching { json.decodeFromJsonElement(SearchRecent.serializer(), item) }.getOrNull()?.takeIf { !it.isEmpty }
        }.take(MOST),
        (element["opened"] as? JsonArray).orEmpty().mapNotNull { item ->
          runCatching { json.decodeFromJsonElement(SearchScope.serializer(), item) }.getOrNull()?.takeIf { key(it) != null }
        }.take(MOST_OPENED),
      )
      else -> SearchRecents()
    }
  }
}

/** [user]'s recents; none without a user. */
fun SearchSettings.recentsOf(user: String?): SearchRecents = SearchRecents.read(user?.let { recent[it] })

fun SearchSettings.withRecents(user: String, recents: SearchRecents): SearchSettings = copy(recent = recent + (user to recents.toJson()))

/** Earlier versions' hidden sections, by `Section` name, as widget ids. `dateRange` was When's custom range, which When now holds. */
private fun oldSection(name: String): SearchWidgetId? = Section.entries.firstOrNull { it.name == name }?.let { section ->
  SearchWidgetId.entries.firstOrNull { it.descriptor.section == section }
}

/** Whether [migrated] has anything to do. */
val SearchSettings.needsMigration: Boolean get() = oldHidden.isNotEmpty()

/**
 * Android search spec D10, once: the sections an earlier version hid go into `searchLayout`'s Hidden, unless the user has arranged
 * the layout already. Then the old list is emptied, so it never runs again.
 */
fun SearchSettings.migrated(): SearchSettings {
  if (!needsMigration) return this
  if (searchLayout != null) return copy(oldHidden = emptySet())
  val layout = oldHidden.mapNotNull(::oldSection).distinct().fold(SearchLayout.read(null)) { layout, id -> layout.hide(id) { true } }
  return copy(searchLayout = layout.toStore, oldHidden = emptySet())
}
