package de.opennoodle.gallery.feature.search

import de.opennoodle.gallery.core.api.PageTimelines
import de.opennoodle.gallery.core.api.TimelineAnchor
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.rest.search.SearchOrder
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * The search open on a page (iOS `SearchSessionModel`): the navigation says where it is and what it asks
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
  /** Typing in the field, one for the account's searches: its text, and the recents it keeps when a search ends or moves. */
  val typing: TypingModel = TypingModel(work),
  /** Clearing a page's selection: App's, from the page's selection bar. */
  private val clearSelection: (page: Int) -> Unit = {},
) {
  /** The spaces the timeline shows, as App reads them: who a person moving into the Library can be. */
  var spaces: () -> de.opennoodle.gallery.core.rest.search.SearchSpaces = { de.opennoodle.gallery.core.rest.search.SearchSpaces() }

  /**
   * The page keeps its own photos, where they stand, while the search asks nothing beyond what the page fixes: no filter, no text,
   * no reference photo, the newest first. The first thing asked swaps its results in; asking nothing again gives the page's photos back.
   * [metResults]: results were shown. A selection made among them goes with them when the search ends; one that never met them, made
   * on the page before or during the search, stays.
   */
  private class Open(var at: SearchAt, val scope: SearchScope, val model: SearchModel, val job: Job) {
    var metResults = false
    var showing: TimelineSource? = null

    /** What was saved into the navigation and has not come back from it yet, oldest first. */
    val saving = ArrayDeque<String>()
  }

  private var now: Open? = null
  private val _model = MutableStateFlow<SearchModel?>(null)

  /** The open search's engine, null while none is open. */
  val model: StateFlow<SearchModel?> = _model.asStateFlow()

  private val _at = MutableStateFlow<SearchAt?>(null)

  private val _showsPage = MutableStateFlow(false)

  /** The open search asks nothing yet: its page shows its own photos and counts them. */
  val showsPage: StateFlow<Boolean> = _showsPage.asStateFlow()

  /** Where it is open. */
  val at: StateFlow<SearchAt?> = _at.asStateFlow()

  /** The navigation's search now. A scope this version cannot read is no search. */
  fun follow(at: SearchAt?) {
    val before = now
    val was = before?.let { OpenSearch(it.scope, it.model.state.value) }
    val scope = at?.let(PageSearch::scopeOf)
    // The page it moved on from, for "Back to …".
    val back = at?.trail?.lastOrNull()?.let { SearchJson.scope(it.scope) }
    if (at == null || scope == null) {
      end()
      return typing.follow(was, null)
    }
    if (before != null && before.at.page == at.page && before.at.scope == at.scope && before.at.tab == at.tab) {
      // The navigation passes on what was saved a moment later: one that a newer save follows is no word of its own.
      val saved = before.saving.indexOf(at.state)
      if (saved >= 0) {
        repeat(saved + 1) { before.saving.removeFirst() }
        if (before.saving.isNotEmpty()) return
      }
      before.at = at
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
    // Where the grid stood before an earlier process searched: only a search that asks something from its start has it.
    var anchor = at.anchor?.takeIf { !PageSearch.stateOf(at).asksNothing }?.let { TimelineAnchor(RowKey(it.high, it.low), it.day, it.offset) }
    val opened = Open(at, scope, model, job)
    model.place = { if (model.state.value.asksNothing) null else pages.placeOn(opened.at.page, anchor) }
    inside.launch {
      combine(model.index, model.state) { index, state -> index to state }.collect { (index, state) ->
        val page = opened.at.page
        if (state.asksNothing) {
          _showsPage.value = true
          if (opened.showing != null) {
            opened.showing = null
            pages.show(page, null)
          }
          return@collect
        }
        _showsPage.value = false
        // Coming from the page's photos, only an answer to something asked takes their place; one to nothing never shows.
        if (index == null || (opened.showing == null && index.results.forState?.asksNothing != false)) return@collect
        opened.showing = index
        opened.metResults = true
        pages.show(page, index, anchor, index.opensAt)
        anchor = null
      }
    }
    inside.launch {
      model.state.drop(1).collect {
        val encoded = PageSearch.encode(it)
        opened.saving.addLast(encoded)
        if (opened.saving.size > SAVING_MOST) opened.saving.removeFirst()
        save(encoded)
      }
    }
    now = opened
    _at.value = at
    _model.value = model
  }

  private val _dropped = Channel<SearchDropped>(Channel.BUFFERED)

  /** What a move dropped: the chrome says so in a toast, each once. */
  val dropped: Flow<SearchDropped> = _dropped.receiveAsFlow()

  /** A move into [into] dropped [filters]: said only when it dropped people; a filter the page fixes is only left unsent. */
  fun tell(filters: Filters, into: SearchScope) {
    if (filters.people.isNotEmpty()) _dropped.trySend(SearchDropped(filters.people.map { it.name }, into))
  }

  private val _said = Channel<String>(Channel.BUFFERED)

  /** What an action from the field came to: the chrome's toast says it, each once. */
  val said: Flow<String> = _said.receiveAsFlow()

  fun say(text: String) {
    _said.trySend(text)
  }

  private val _asking = MutableStateFlow<SearchQuestion?>(null)

  /** A question the chrome asks before an action goes on: "Add all 6,000 results?". */
  val asking: StateFlow<SearchQuestion?> = _asking.asStateFlow()

  /** Asks [count]'s question and waits for the answer; another question meanwhile is declined. */
  suspend fun ask(count: Int): Boolean {
    val question = SearchQuestion(count)
    _asking.value?.answer?.complete(false)
    _asking.value = question
    return try {
      question.answer.await()
    } finally {
      if (_asking.value === question) _asking.value = null
    }
  }

  /** Back on the page's own photos, where they stood. */
  private fun end() {
    val was = now ?: return
    now = null
    _at.value = null
    _model.value = null
    // What was selected among the results goes with them, before they go, so that nobody is told they vanished; a selection that
    // never met results stays.
    if (was.metResults) clearSelection(was.at.page)
    _showsPage.value = false
    if (was.showing != null) pages.show(was.at.page, null)
    was.job.cancel()
    was.model.close()
  }

  companion object {
    /** Where [page]'s grid stands, as the navigation keeps it. */
    fun anchorOf(pages: PageTimelines, page: Int): SearchAnchor? =
      pages.position(page)?.let { SearchAnchor(it.row.high, it.row.low, it.day, it.offset) }
  }
}

/** "Add all [count] results?" and its answer. */
class SearchQuestion(val count: Int) {
  val answer = kotlinx.coroutines.CompletableDeferred<Boolean>()
}

/** Nothing asked beyond what the page fixes: no filter, no text or reference photo, and the page's own order, the newest first. */
val SearchState.asksNothing: Boolean get() = isEmpty && order == SearchOrder.Newest

/** People a move left behind, by name ("" for one unnamed), and the scope it moved into. */
data class SearchDropped(val names: List<String>, val into: SearchScope)

/** Saves the navigation may still pass on: more are never waited for. */
private const val SAVING_MOST = 32
