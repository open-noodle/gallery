package de.opennoodle.gallery.feature.search

import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.PagePlace
import de.opennoodle.gallery.core.api.SearchSettings
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.rest.search.Options
import de.opennoodle.gallery.core.rest.search.Results
import de.opennoodle.gallery.core.rest.search.SearchCapabilities
import de.opennoodle.gallery.core.rest.search.SearchCore
import de.opennoodle.gallery.core.rest.search.SearchLayout
import de.opennoodle.gallery.core.rest.search.SearchQuickBar
import de.opennoodle.gallery.core.rest.search.SearchWidget
import de.opennoodle.gallery.core.rest.search.SearchWidgetId
import de.opennoodle.gallery.core.rest.search.SearchWidgetState
import de.opennoodle.gallery.core.rest.search.WidgetOption
import de.opennoodle.gallery.core.rest.search.widgets
import de.opennoodle.gallery.core.rest.search.clear
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchServer
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.SearchTiming
import de.opennoodle.gallery.core.rest.search.Section
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId

/** What the screen tells of its photos: one of these, and the count beside it. */
enum class Answer {
  /** Asked, not answered yet: the last photos stay, dimmed. */
  Searching,
  Shown,
  Nothing,
  Failed,
  /** No server: what was found last stays to look at. */
  Offline,
}

/**
 * One opening of search on one screen. It holds the engine and the grid's index of the newest answer, and remembers what was
 * searched for. Everything the screen shows comes from here; nothing outlives [close].
 */
@androidx.compose.runtime.Stable
class SearchModel(
  val scope: SearchScope,
  server: SearchServer,
  parent: CoroutineScope,
  initial: SearchState,
  private val settings: AppSettingsPort,
  /** The signed-in user, whose recent searches these are. */
  private val user: String?,
  val online: StateFlow<Boolean>,
  today: () -> LocalDate = LocalDate::now,
  timing: SearchTiming = SearchTiming(),
  /** The page whose grid the results stand in. */
  private val beside: TimelineScope = TimelineScope.Other(ResultsIndex.SEARCH, ""),
  /** The scope's options read ahead ([de.opennoodle.gallery.core.rest.search.SearchWarmUp]). */
  warmed: Options? = null,
  private val zone: ZoneId = ZoneId.systemDefault(),
) : AutoCloseable {
  private val work = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[kotlinx.coroutines.Job]))
  val core = SearchCore(scope, server, work, initial, today, zone, timing, warmed)
  val state: StateFlow<SearchState> get() = core.state
  val options: StateFlow<Options> get() = core.options

  private val _index = MutableStateFlow<ResultsIndex?>(null)
  /** The grid of the newest answer to the question asked. An older one stays until it is replaced. */
  val index: StateFlow<ResultsIndex?> = _index.asStateFlow()

  /** The server was away since the last answer that had it; read and written only by [answer]'s combine, which runs one at a time. */
  private var wasAway = false

  val answer: StateFlow<Answer> = combine(core.results, core.state, online, _index) { results, state, online, index ->
    // What failed while the server was away is asked again once it is back: "Couldn't search" stayed until Retry was tapped.
    // Decided here, where Offline is shown: a watcher of its own could miss a short absence that the answer did show.
    if (!online) wasAway = true
    else if (wasAway) {
      wasAway = false
      if (results.error != null) core.retry()
    }
    when {
      !online -> Answer.Offline
      results.error != null -> Answer.Failed
      results.loading || results.forState != state -> Answer.Searching
      index?.results?.let { it.round == results.round } != true -> Answer.Searching
      (results.total ?: results.hits?.size ?: 0) == 0 -> Answer.Nothing
      else -> Answer.Shown
    }
  }.stateIn(work, SharingStarted.Eagerly, Answer.Searching)

  /** The count beside the photos: the results' own, or the options' where the results cannot say (pages). */
  val total: StateFlow<Int?> = combine(core.results, core.options, core.state) { results, options, state ->
    if (results.forState != state) null else results.total ?: options.total?.takeIf { options.forState == state }
  }.stateIn(work, SharingStarted.Eagerly, null)

  val prefs: StateFlow<SearchSettings> = settings.state.map { it.search }.stateIn(work, SharingStarted.Eagerly, settings.state.value.search)

  /** Where the user is in the page searched: the next answer opens there. */
  var place: suspend () -> PagePlace? = { null }

  init {
    work.launch {
      core.results.collectLatest { results ->
        if (results.loading || results.source == null || results.forState != core.state.value) return@collectLatest
        val now = _index.value
        if (now != null && now.results.round == results.round && now.results.forState == results.forState) return@collectLatest
        val next = ResultsIndex(results, work, beside, zone, page = { number -> core.page(number, results) }) { month -> core.bucket(month, results) }
        try {
          place()?.let { next.open(it) }
        } catch (asked: CancellationException) {
          // Another question meanwhile.
          next.close()
          throw asked
        }
        _index.value = next
        now?.close()
      }
    }
  }

  fun update(change: (SearchState) -> SearchState) = core.update(change)

  /**
   * The quick bar as this page shows it: the stored quick filters that show here, at most five, and how many filters
   * on elsewhere the Filters button counts. Before the server is read nothing is hidden for it; a failed read counts as stock Immich.
   */
  val quickBar: StateFlow<SearchQuickBar> = combine(core.state, core.options, core.capabilities, core.scopeAvailability, prefs) { state, options, capabilities, whole, prefs ->
    SearchQuickBar(SearchLayout.read(prefs.searchLayout).quickIds, state, scope, capabilities ?: UNREAD, options, whole)
  }.stateIn(work, SharingStarted.Eagerly, SearchQuickBar(SearchWidget.defaultQuick, core.state.value, scope, UNREAD, core.options.value, null))

  /**
   * Every widget as this page shows it (the Filters page): those hidden here (fixed by the page, unsupported, empty for
   * the whole scope) are left out; greyed ones are not enabled.
   */
  val widgetStates: StateFlow<Map<SearchWidgetId, SearchWidgetState>> = combine(core.state, core.options, core.capabilities, core.scopeAvailability) { state, options, capabilities, whole ->
    state.widgets(SearchWidgetId.entries, scope, capabilities ?: UNREAD, options, whole).associateBy { it.id }
  }.stateIn(work, SharingStarted.Eagerly, core.state.value.widgets(SearchWidgetId.entries, scope, UNREAD, core.options.value, null).associateBy { it.id })

  /** The Filters page's arrangement as the settings keep it (`searchLayout`). */
  val layout: StateFlow<SearchLayout> = prefs.map { SearchLayout.read(it.searchLayout) }.stateIn(work, SharingStarted.Eagerly, SearchLayout.read(prefs.value.searchLayout))

  /** The server as far as it is known, for what shows here; unread, nothing is hidden for it. */
  val capabilities: SearchCapabilities get() = core.capabilities.value ?: UNREAD

  /** A toggle's tap: on, or off again. */
  fun flip(widget: SearchWidgetId) = core.update { it.copy(filters = widget.descriptor.flip(it.filters)) }

  /** A value of a picker: chosen, or taken back. It applies at once. */
  fun select(widget: SearchWidgetId, option: WidgetOption) = core.update { it.copy(filters = widget.descriptor.select(option, it.filters)) }

  /** A picker's Clear. */
  fun clear(widget: SearchWidgetId) = core.update { it.clear(widget) }

  /** A text query. Typing keeps it among the recent searches when the search ends or moves, never here. */
  fun submit(text: String) = core.update { it.submit(text.trim()) }

  fun prefs(change: (SearchSettings) -> SearchSettings) = settings.change { it.copy(search = change(it.search)) }

  fun retry() = core.retry()

  /** What a section of the filters is: there, grey, or not there (#910). */
  fun sectionState(section: Section, state: SearchState = core.state.value, options: Options = core.options.value): SectionState =
    sectionState(section, scope, state, core.scopeAvailability.value, options.availability)

  override fun close() {
    _index.value?.close()
    core.close()
    work.cancel()
  }

  internal companion object {
    /** A server not read yet: every widget may show until it is. */
    val UNREAD = SearchCapabilities(isGallery = true, searchOptions = true, localTakenRange = true)
  }
}
