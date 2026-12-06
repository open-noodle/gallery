package de.opennoodle.gallery.feature.search

import de.opennoodle.gallery.core.api.PageTimelines
import de.opennoodle.gallery.core.api.TimelineAnchor
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.SearchAnchor
import de.opennoodle.gallery.core.model.SearchAt
import de.opennoodle.gallery.core.rest.search.Filters
import de.opennoodle.gallery.core.rest.search.OpenSearch
import de.opennoodle.gallery.core.rest.search.SearchJson
import de.opennoodle.gallery.core.rest.search.Options
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.TypingModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * The search open on a page (search spec 4.1, 4.7; iOS `SearchSessionModel`): the navigation says where it is and what it asks
 * ([SearchAt]); this follows it, holding one [SearchModel] at a time and showing its answer in the page's own grid through
 * [pages], and puts the page's photos back, where they stood, when it ends.
 */
class SearchSession(
  private val work: CoroutineScope,
  private val pages: PageTimelines,
  /** A search's engine for [SearchScope], starting at [SearchState]; null where nobody is signed in. */
  private val open: (SearchScope, SearchState, Options?, CoroutineScope) -> SearchModel?,
  /** The scope's options read ahead, for the first search of it. */
  private val warmed: (SearchScope) -> Options? = { null },
  /** What the user asked changed: the navigation keeps it, for after the process ended. */
  private val save: (String) -> Unit = {},
  /** Typing in the field, one for the account's searches: its text, and the recents it keeps when a search ends or moves (4.4). */
  val typing: TypingModel = TypingModel(work),
) {
  private class Open(val at: SearchAt, val scope: SearchScope, val model: SearchModel, val job: Job)

  private var now: Open? = null
  private val _model = MutableStateFlow<SearchModel?>(null)

  /** The open search's engine, null while none is open. */
  val model: StateFlow<SearchModel?> = _model.asStateFlow()

  private val _at = MutableStateFlow<SearchAt?>(null)

  /** Where it is open. */
  val at: StateFlow<SearchAt?> = _at.asStateFlow()

  /** The navigation's search now. A scope this version cannot read is no search. */
  fun follow(at: SearchAt?) {
    val before = now
    val was = before?.let { OpenSearch(it.scope, it.model.state.value) }
    val scope = at?.let(PageSearch::scopeOf)
    // The page it moved on from, for "Back to …" (21h).
    val back = at?.trail?.lastOrNull()?.let { SearchJson.scope(it.scope) }
    if (at == null || scope == null) {
      end()
      return typing.follow(was, null)
    }
    if (before != null && before.at.page == at.page && before.at.scope == at.scope && before.at.tab == at.tab) {
      now = Open(at, before.scope, before.model, before.job)
      _at.value = at
      val state = PageSearch.stateOf(at)
      if (state != before.model.state.value) before.model.update { state }
      return typing.follow(was, OpenSearch(scope, state), back)
    }
    end()
    // A search that ended or moved to another page is a recent; one that changed on its page is not.
    typing.follow(was, OpenSearch(scope, PageSearch.stateOf(at)), back)
    val job = SupervisorJob(work.coroutineContext[Job])
    val inside = CoroutineScope(work.coroutineContext + job)
    val model = open(scope, PageSearch.stateOf(at), warmed(scope), inside)
    if (model == null) {
      job.cancel()
      return
    }
    val anchor = at.anchor?.let { TimelineAnchor(RowKey(it.high, it.low), it.day, it.offset) }
    inside.launch { model.index.collect { index -> if (index != null) pages.show(at.page, index, anchor) } }
    inside.launch { model.state.drop(1).collect { save(PageSearch.encode(it)) } }
    now = Open(at, scope, model, job)
    _at.value = at
    _model.value = model
  }

  private val _dropped = Channel<SearchDropped>(Channel.BUFFERED)

  /** What a move dropped (21h, search spec 11.3): the chrome says so in a toast, each once. */
  val dropped: Flow<SearchDropped> = _dropped.receiveAsFlow()

  /** A move into [into] dropped [filters]: said only when it dropped people; a filter the page fixes is only left unsent. */
  fun tell(filters: Filters, into: SearchScope) {
    if (filters.people.isNotEmpty()) _dropped.trySend(SearchDropped(filters.people.map { it.name }, into))
  }

  /** Back on the page's own photos, where they stood. */
  private fun end() {
    val was = now ?: return
    now = null
    _at.value = null
    _model.value = null
    pages.show(was.at.page, null)
    was.job.cancel()
    was.model.close()
  }

  companion object {
    /** Where [page]'s grid stands, as the navigation keeps it. */
    fun anchorOf(pages: PageTimelines, page: Int): SearchAnchor? =
      pages.position(page)?.let { SearchAnchor(it.row.high, it.row.low, it.day, it.offset) }
  }
}

/** People a move left behind, by name ("" for one unnamed), and the scope it moved into. */
data class SearchDropped(val names: List<String>, val into: SearchScope)
