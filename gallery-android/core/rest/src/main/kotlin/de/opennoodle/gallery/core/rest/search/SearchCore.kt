package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.core.model.AppException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeParseException

/** Pauses, in milliseconds. Tests set them to nothing. */
data class SearchTiming(
  val options: Long = 150,
  val results: Long = 300,
  /** After a stale answer, then twice as long each time, up to [staleMost]. */
  val stale: Long = 2_000,
  val staleMost: Long = 30_000,
)

enum class ResultsSource {
  /** `/timeline/buckets` and `/timeline/bucket`. */
  Timeline,

  /** Pages of `/search/smart`. */
  Smart,

  /** Pages of `/search/metadata`: photos without a tag, and every browse on stock Immich. */
  Metadata,
}

/**
 * The results of one state. [forState] is the question they answer and [round] the request that brought them: a next page keeps
 * the round, a new question starts another. A month of [buckets] is asked with exactly [params], never with a newer state's.
 */
data class Results(
  val loading: Boolean = false,
  val source: ResultsSource? = null,
  /** Where it is known: the months' sum, or stock Immich's statistics. */
  val total: Int? = null,
  val buckets: List<SearchBucket>? = null,
  val hits: List<SearchHit>? = null,
  val nextPage: Int? = null,
  val error: Throwable? = null,
  val params: SearchParams? = null,
  val order: SearchOrder = SearchOrder.Newest,
  val byUpload: Boolean = false,
  val forState: SearchState? = null,
  val round: Int = 0,
)

/**
 * One opening of search on one screen (`search.providers.dart`): the state, the options of it and its results. Options come in two
 * steps, availability (the chips) and then every list at once; results by their own pause. An answer to an older state is never
 * shown: a newer question cancels the older one. What the server can do is read again at every opening, since it may have been
 * upgraded or be another one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchCore(
  val scope: SearchScope,
  private val server: SearchServer,
  parent: CoroutineScope,
  initial: SearchState = SearchState(),
  private val today: () -> LocalDate = LocalDate::now,
  private val zone: ZoneId = ZoneId.systemDefault(),
  private val timing: SearchTiming = SearchTiming(),
  /** The scope's unfiltered options read ahead ([SearchWarmUp]), shown until this opening's own answer them. */
  warmed: Options? = null,
) : AutoCloseable {
  private val work = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
  private val _state = MutableStateFlow(initial)
  val state: StateFlow<SearchState> = _state.asStateFlow()

  private val _options = MutableStateFlow(warmed?.takeIf { initial.isEmpty } ?: Options())
  val options: StateFlow<Options> = _options.asStateFlow()

  private val _results = MutableStateFlow(Results(loading = true))
  val results: StateFlow<Results> = _results.asStateFlow()

  private val _capabilities = MutableStateFlow<SearchCapabilities?>(null)
  /** Null until known. */
  val capabilities: StateFlow<SearchCapabilities?> = _capabilities.asStateFlow()

  /** The whole scope's availability (#910's "hide"), from the unfiltered answer, kept for this opening. */
  private val _scopeAvailability = MutableStateFlow(warmed?.availability)
  val scopeAvailability: StateFlow<SearchAvailability?> = _scopeAvailability.asStateFlow()
  private var scopeStale = false
  private var staleRetries = 0

  private var asked: Deferred<SearchCapabilities>? = null
  private val optionRounds = Channel<Long>(Channel.CONFLATED)
  private val resultRounds = Channel<Long>(Channel.CONFLATED)
  private var round = 0

  init {
    work.launch { optionRounds.receiveAsFlow().collectLatest { wait -> delay(wait); loadOptions() } }
    work.launch { resultRounds.receiveAsFlow().collectLatest { wait -> delay(wait); loadResults() } }
    // Search just opened: no pause.
    optionRounds.trySend(0)
    resultRounds.trySend(0)
  }

  /** Every change of the state goes through here. */
  fun update(change: (SearchState) -> SearchState) {
    val before = _state.value
    val after = change(before)
    if (after == before) return
    _state.value = after
    staleRetries = 0
    optionRounds.trySend(timing.options)
    resultRounds.trySend(timing.results)
  }

  /** After a failure: the same state asked again at once. What the server can do is asked again where that had failed. */
  fun retry() {
    _options.update { it.restart(it.facetsSupported, it.hasCounts) }
    optionRounds.trySend(0)
    if (_results.value.error != null) resultRounds.trySend(0)
  }

  /** Once per opening, and again after it failed. */
  private suspend fun capabilities(): SearchCapabilities = synchronized(this) {
    asked?.takeUnless { it.isCompleted && it.getCompletionExceptionOrNull() != null }
      ?: work.async { server.capabilities().also { _capabilities.value = it } }.also { asked = it }
  }.await()

  private fun params(state: SearchState, capabilities: SearchCapabilities) = paramsOf(scope, state, capabilities, today(), zone)

  private suspend fun loadOptions() {
    val capabilities = try {
      capabilities()
    } catch (e: AppException) {
      _options.update { it.withError(e) }
      return
    }
    val state = _state.value
    if (!capabilities.isGallery) {
      _options.value = Options.Unsupported.copy(forState = state)
      return
    }
    val params = params(state, capabilities)
    if (!capabilities.searchOptions) return loadFallback(params, state)

    _options.update { it.restart(facetsSupported = true, hasCounts = true, state = state) }
    val availability = try {
      server.options(params)
    } catch (e: AppException) {
      _options.update { it.withError(e) }
      return
    }
    _options.update { it.merge(availability) }
    if (state.isEmpty && availability.availability != null) {
      _scopeAvailability.value = availability.availability
      scopeStale = availability.stale
    }
    coroutineScope {
      for (dimension in SearchDimension.entries) launch {
        try {
          val part = server.options(params, setOf(dimension))
          _options.update { it.merge(part, listOf(dimension)) }
        } catch (e: AppException) {
          _options.update { it.withError(e, listOf(dimension)) }
        }
      }
    }
    // The remembered whole-scope answer was stale and a filter is set since, or search came back with filters set and has none:
    // this round did not give it.
    if ((scopeStale || _scopeAvailability.value == null) && !_state.value.isEmpty) {
      try {
        val part = server.options(params(SearchState(), capabilities))
        _scopeAvailability.value = part.availability ?: _scopeAvailability.value
        scopeStale = part.stale
      } catch (_: AppException) {
        // The next round tries again.
      }
    }
    // Served from the server's cache while it refreshes: asked again, each wait twice the last.
    if (_options.value.stale || scopeStale) {
      val wait = (timing.stale shl staleRetries.coerceIn(0, 10)).coerceAtMost(timing.staleMost)
      staleRetries++
      optionRounds.trySend(wait)
    } else {
      staleRetries = 0
    }
  }

  /** An older Gallery: the suggestion lists without counts, the months from the timeline, then each country's cities. */
  private suspend fun loadFallback(params: SearchParams, state: SearchState) {
    _options.update { it.restart(facetsSupported = true, hasCounts = false, state = state) }
    val part = try {
      server.fallbackOptions(params)
    } catch (e: AppException) {
      _options.update { it.withError(e) }
      return
    }
    // Months come from the timeline, the rest is all there is. Cities follow.
    val lists = SearchDimension.entries - SearchDimension.Time
    _options.value = Options(hasCounts = false, forState = state).merge(part, lists)
    if (state.isEmpty) _scopeAvailability.value = part.availability
    coroutineScope {
      launch {
        try {
          val months = server.timeBuckets(params, SearchOrder.Newest).mapNotNull(::monthOf)
          _options.update { it.copy(months = months, answered = it.answered + SearchDimension.Time) }
        } catch (e: AppException) {
          _options.update { it.withError(e, listOf(SearchDimension.Time)) }
        }
      }
      for (country in part.countries.orEmpty()) launch {
        try {
          val cities = server.fallbackCities(params, country.country)
          _options.update { it.withCities(country.country, cities) }
        } catch (_: AppException) {
          // The country stays without cities.
        }
      }
    }
  }

  private suspend fun loadResults() {
    val before = _results.value
    _results.value = before.copy(loading = true, error = null)
    val generation = ++round
    try {
      val capabilities = capabilities()
      val state = _state.value
      val stock = !capabilities.isGallery
      val params = params(state, capabilities).let { if (stock) it.upstreamOnly() else it }
      val order = state.order
      when {
        state.isQueryMode -> {
          val page = server.smart(params, 1, order)
          _results.value = Results(
            source = ResultsSource.Smart, hits = page.hits, nextPage = page.nextPage, params = params, order = order,
            byUpload = scope.byUpload, forState = state, round = generation,
          )
        }
        stock || params.untagged -> coroutineScope {
          val total = if (stock) async { server.statistics(params) } else null
          val page = server.metadata(params, 1, order)
          _results.value = Results(
            source = ResultsSource.Metadata, total = total?.await(), hits = page.hits, nextPage = page.nextPage, params = params,
            order = order, byUpload = scope.byUpload, forState = state, round = generation,
          )
        }
        else -> {
          val buckets = server.timeBuckets(params, order, scope.byUpload)
          _results.value = Results(
            source = ResultsSource.Timeline, buckets = buckets, total = buckets.sumOf { it.count }, params = params, order = order,
            byUpload = scope.byUpload, forState = state, round = generation,
          )
        }
      }
    } catch (e: AppException) {
      _results.value = Results(error = e, source = before.source)
    }
  }

  /** One month of a browse answer, asked as that answer was. */
  suspend fun bucket(month: String, of: Results = _results.value): List<SearchHit> {
    val params = of.params ?: return emptyList()
    return server.timeBucket(params, month, of.order, of.byUpload)
  }

  /** Page [number] of a paged answer, asked as its first page was. */
  suspend fun page(number: Int, of: Results = _results.value): SearchPage {
    val params = of.params ?: return SearchPage(emptyList(), null)
    return when (of.source) {
      ResultsSource.Smart -> server.smart(params, number, of.order)
      ResultsSource.Metadata -> server.metadata(params, number, of.order)
      else -> SearchPage(emptyList(), null)
    }
  }

  /**
   * Every photo of [of], each month or page read as its first was, each photo once ("Add all N to an album…", search spec 4.4). Null
   * where it has no answer to read.
   */
  suspend fun all(of: Results = _results.value): List<SearchHit>? {
    if (of.params == null || of.loading || of.error != null) return null
    val seen = HashSet<String>()
    val found = ArrayList<SearchHit>()
    fun add(hits: List<SearchHit>) = hits.forEach { if (seen.add(it.id)) found += it }
    when (of.source) {
      ResultsSource.Timeline -> of.buckets.orEmpty().forEach { add(bucket(it.month, of)) }
      ResultsSource.Smart, ResultsSource.Metadata -> {
        add(of.hits.orEmpty())
        var next = of.nextPage
        while (next != null) {
          val page = page(next, of)
          add(page.hits)
          next = page.nextPage.takeIf { page.hits.isNotEmpty() && it != next }
        }
      }
      null -> return null
    }
    return found
  }

  override fun close() = work.cancel()
}

/** The month of a bucket. */
internal fun monthOf(bucket: SearchBucket): MonthCount? = try {
  LocalDate.parse(bucket.month.take(10)).let { MonthCount(it.year, it.monthValue, bucket.count) }
} catch (_: DateTimeParseException) {
  null
}
