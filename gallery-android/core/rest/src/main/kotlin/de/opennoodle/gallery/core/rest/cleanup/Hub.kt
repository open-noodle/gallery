package de.opennoodle.gallery.core.rest.cleanup

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What is known of the server before any cleanup request is made. */
enum class ServerKind {
  /** Its version is not known yet. */
  Unknown,
  Stock,
  Gallery,
  ;

  companion object {
    /**
     * As the sync request list decides (`libraryCleanupServerKind`): the declared sync types when there are any, else a fork version
     * above 5.0.0. While the version is unknown the probe waits.
     */
    fun of(version: Triple<Int, Int, Int>?, declaredSyncTypes: Set<String>?): ServerKind = when {
      declaredSyncTypes != null -> if ("SharedSpacesV1" in declaredSyncTypes) Gallery else Stock
      version == null || version == Triple(0, 0, 0) -> Unknown
      compareValuesBy(version, Triple(5, 0, 0), { it.first }, { it.second }, { it.third }) > 0 -> Gallery
      else -> Stock
    }
  }
}

sealed interface Support {
  /** Nothing has been asked yet. */
  data object Unknown : Support

  /** Stock Immich, or a Gallery that answered 404 (no cleanup) or 403 (no permission): for good. */
  data object Unsupported : Support

  /** The probe failed on the network or with a 5xx: hidden for now, asked again when Library next opens. */
  data object Unavailable : Support

  /** [calendar] is the probe's, which the overview reuses. Null where it is known from before and not read in this process yet. */
  data class Supported(val calendar: CleanupCalendar?) : Support
}

/** One quick win's count as the overview holds it. */
sealed interface CountState {
  data object Loading : CountState

  data class Loaded(val count: QueueCount) : CountState

  /** The count failed: the card still opens, without a figure. */
  data object Failed : CountState

  /** Refused (403): the user may not use this queue, so its card is not shown. */
  data object Hidden : CountState
}

/** A commit to acknowledge: "Saved · 8 moved to trash · pick up at photo 17 any time", with Undo where the trash has them. */
class Applied(val result: ApplyResult, val queue: CleanupQueue, val resumeAt: Int?, val undo: () -> Unit)

/** Where a saved rewind left off: "Resume · 16 of 42". */
data class Resume(val decided: Int, val total: Int)

/** What the today card shows after its counts. */
data class DayPhotos(val collage: List<CleanupPhoto>, val preview: List<CleanupPhoto>, val city: String?, val resume: Resume?)

sealed interface DayState {
  data object Loading : DayState

  data class Failed(val error: AppError) : DayState

  /** [photos] is null while they load: the card shows what it has without them. */
  data class Ready(val monthDay: Int, val years: List<RewindYear>, val photos: DayPhotos?) : DayState {
    val photoCount: Int get() = years.sumOf { it.count }
    val busiest: RewindYear? get() = busiestYear(years)
  }
}

data class OverviewState(
  val today: Int,
  val calendar: CleanupCalendar? = null,
  val day: DayState = DayState.Loading,
  val counts: Map<CleanupQueue, CountState> = CleanupQueue.quickWins.associateWith { CountState.Loading },
  val covers: Map<CleanupQueue, CleanupPhoto> = emptyMap(),
  /** Null while it loads, and with the trash off, when it is not asked. */
  val trash: TrashTotal? = null,
  val trashEnabled: Boolean = false,
  val refreshing: Boolean = false,
) {
  /** "Could still free": every shown quick win's bytes, once each has answered. */
  val couldFree: Long?
    get() = if (counts.values.any { it == CountState.Loading }) null else counts.values.sumOf { (it as? CountState.Loaded)?.count?.bytes ?: 0 }

  val shownQuickWins: List<CleanupQueue> get() = CleanupQueue.quickWins.filter { counts[it] != CountState.Hidden }
}

/**
 * Library Cleanup for one signed-in session: whether the server has it (asked once per connection with `GET /cleanup/calendar`), the
 * calendar, and the day data that the Library row and the overview share, so that opening the overview from Library asks nothing twice.
 * Called from one thread, which [scope] runs on.
 */
class CleanupHub(
  private val scope: CoroutineScope,
  val server: CleanupServer,
  val store: MarksStore,
  val user: RemoteId,
  private val kind: () -> ServerKind,
  val trashEnabled: () -> Boolean,
  /** What the last probe of this account said, kept across process deaths, so that the Library row stays while offline. */
  private val remembered: suspend () -> Boolean? = { null },
  private val remember: suspend (Boolean) -> Unit = {},
) {
  private val _support = MutableStateFlow<Support>(Support.Unknown)
  val support: StateFlow<Support> = _support

  /** Set once the duplicates were refused: no Duplicates card, nothing asked again about them. */
  private val _duplicatesForbidden = MutableStateFlow(false)
  val duplicatesForbidden: StateFlow<Boolean> = _duplicatesForbidden

  private var probing: Deferred<Support>? = null
  private val years = HashMap<Int, Deferred<List<RewindYear>>>()

  /** Asks the server, unless that was answered for good. Library calls it when it opens; a stock server is never asked. */
  fun probe(): Deferred<Support> {
    probing?.let { running -> if (running.isActive || _support.value !is Support.Unavailable && _support.value !is Support.Unknown) return running }
    return scope.async {
      val said = when (kind()) {
        ServerKind.Unknown -> Support.Unknown
        ServerKind.Stock -> Support.Unsupported
        ServerKind.Gallery -> {
          if (_support.value == Support.Unknown && remembered() == true) _support.value = Support.Supported(null)
          try {
            Support.Supported(server.calendar())
          } catch (e: Exception) {
            when (errorOf(e)) {
              AppError.Unsupported, AppError.Gone, AppError.Forbidden -> Support.Unsupported
              // Known from before: still there, and says it needs the server.
              else -> if (_support.value is Support.Supported) _support.value else Support.Unavailable
            }
          }
        }
      }
      _support.value = said
      if (said is Support.Supported && said.calendar != null) remember(true)
      if (said == Support.Unsupported && kind() == ServerKind.Gallery) remember(false)
      said
    }.also { probing = it }
  }

  /** Reads the calendar again (pull to refresh, a finished day), keeping the old one when that fails. */
  suspend fun refreshCalendar() {
    if (_support.value !is Support.Supported) return
    try {
      _support.value = Support.Supported(server.calendar())
    } catch (e: Exception) {
      errorOf(e)
    }
  }

  /** The years of a date with their counts, newest first. Shared by the Library row and the today card. */
  fun yearsOf(monthDay: Int, again: Boolean = false): Deferred<List<RewindYear>> {
    years[monthDay]?.takeIf { !again }?.let { return it }
    lateinit var asked: Deferred<List<RewindYear>>
    asked = scope.async {
      try {
        server.rewindYears(monthDay)
      } catch (e: Exception) {
        // A failure is not kept: the next to look asks again.
        if (years[monthDay] === asked) years.remove(monthDay)
        throw e
      }
    }
    years[monthDay] = asked
    return asked
  }

  fun forbidDuplicates() {
    _duplicatesForbidden.value = true
  }

  /** Runs [work] on the hub's thread, from whichever thread asks (a background run's). */
  suspend fun <T> onHub(work: suspend CleanupHub.() -> T): T = scope.async { work() }.await()

  /** A quick win's count as the overview asks it: refused (403) it is hidden, and so are Duplicates once they were refused. */
  suspend fun countOf(queue: CleanupQueue): CountState {
    if (queue == CleanupQueue.Duplicates && duplicatesForbidden.value) return CountState.Hidden
    return try {
      CountState.Loaded(server.count(queue, null))
    } catch (e: Exception) {
      if (errorOf(e) == AppError.Forbidden) CountState.Hidden else CountState.Failed
    }
  }

  /**
   * A quick win's cover as the overview shows it, once its [count] is in: its first photo where the web loads one, and only for a queue
   * with something in it. Decorative: null for none, and for a failure, which leaves the icon.
   */
  suspend fun coverOf(queue: CleanupQueue, count: CountState): CleanupPhoto? {
    if (queue !in CleanupQueue.covered || count !is CountState.Loaded || count.count.count == 0) return null
    return try {
      server.page(queue, null, 1, null).items.firstOrNull()
    } catch (e: Exception) {
      errorOf(e)
      null
    }
  }

  fun overview(today: () -> Int): OverviewModel = OverviewModel(scope, this, today)

  /** [on] is the page's: the session ends with it. */
  fun session(
    key: SessionKey, actions: CleanupActions, filters: CleanupFilters?, saveFilters: (CleanupFilters) -> Unit, pageSize: Int = CleanupServer.PAGE_SIZE,
    withCount: Boolean = true, on: CoroutineScope = scope,
  ) = PhotoSession(key, on, server, actions, store, user, trashEnabled, filters, saveFilters, { refreshCalendar() }, pageSize, withCount = withCount)

  fun series(queue: CleanupQueue, actions: CleanupActions, pageSize: Int = CleanupServer.PAGE_SIZE, on: CoroutineScope = scope) =
    SeriesSession(queue, on, server, actions, store, user, trashEnabled, ::forbidDuplicates, pageSize)

  /**
   * What was just applied, for the page the user goes back to: it says so and may offer the trash's undo. Taken once by whoever shows
   * it; [Applied.undo] runs in the hub's scope, which outlives the session's page.
   */
  val applied = MutableStateFlow<Applied?>(null)

  fun announce(result: ApplyResult, queue: CleanupQueue, resumeAt: Int?, restore: suspend (ApplyResult) -> List<RemoteId>) {
    applied.value = Applied(result, queue, resumeAt) { scope.launch { restore(result) } }
  }

  /** The pending marks kept for a date, or null. */
  suspend fun savedDay(monthDay: Int): MarkBook? = store.load(MarksStore.rewindKey(user, monthDay))

  /**
   * The date's photos as the web banner loads them: the busiest year's, for the collage and the city. With marks kept for the date, every
   * year's, so that "Resume · 16 of 42" is where the rewind opens.
   */
  suspend fun dayPhotos(monthDay: Int, years: List<RewindYear>): DayPhotos {
    val busiest = busiestYear(years) ?: return DayPhotos(emptyList(), emptyList(), null, null)
    val saved = savedDay(monthDay)
    if (saved == null) {
      val photos = server.rewindPhotos(monthDay, busiest.year)
      return DayPhotos(photos.take(COLLAGE), photos.take(PREVIEW), dominantCity(photos), null)
    }
    val lists = coroutineScope { years.map { y -> async { server.rewindPhotos(monthDay, y.year) } }.awaitAll() }
    val all = lists.flatten()
    val busiestPhotos = lists[years.indexOf(busiest)]
    val kept = all.count { it.kept }
    val marked = all.count { !it.kept && saved[it.id] != null }
    return DayPhotos(busiestPhotos.take(COLLAGE), busiestPhotos.take(PREVIEW), dominantCity(busiestPhotos), if (marked == 0) null else Resume(kept + marked, all.size))
  }

  companion object {
    const val COLLAGE = 3
    const val PREVIEW = 4
  }
}

/** The overview's data (`library_cleanup_overview.providers.dart`). The today card needs only the calendar and the day's years. */
class OverviewModel internal constructor(private val scope: CoroutineScope, private val hub: CleanupHub, private val today: () -> Int) {
  private val _state = MutableStateFlow(OverviewState(today(), trashEnabled = hub.trashEnabled()))
  val state: StateFlow<OverviewState> = _state
  private var started = false

  fun start() {
    if (started) return
    started = true
    scope.launch { hub.support.collect { s -> if (s is Support.Supported && s.calendar != null) _state.update { it.copy(calendar = s.calendar) } } }
    scope.launch { load(again = false) }
  }

  /** Pull to refresh: every section again. Returns once each has answered. */
  suspend fun refresh() {
    _state.update { it.copy(refreshing = true) }
    try {
      coroutineScope {
        launch { hub.refreshCalendar() }
        load(again = true)
      }
    } finally {
      _state.update { it.copy(refreshing = false) }
    }
  }

  fun retryDay() {
    scope.launch { loadDay(_state.value.today, again = true) }
  }

  private suspend fun load(again: Boolean) = coroutineScope {
    val monthDay = today()
    val trashOn = hub.trashEnabled()
    _state.update { it.copy(today = monthDay, trashEnabled = trashOn) }
    if (_state.value.calendar == null) launch { (hub.probe().await() as? Support.Supported)?.calendar ?: hub.refreshCalendar() }
    launch { loadDay(monthDay, again) }
    for (queue in CleanupQueue.quickWins) launch { loadCount(queue) }
    if (trashOn) launch {
      val total = try {
        hub.server.trash()
      } catch (e: Exception) {
        errorOf(e)
        null
      }
      _state.update { it.copy(trash = total) }
    }
  }

  private suspend fun loadDay(monthDay: Int, again: Boolean) {
    if (_state.value.day !is DayState.Ready || again) {
      if (_state.value.day is DayState.Failed) _state.update { it.copy(day = DayState.Loading) }
    }
    val years = try {
      hub.yearsOf(monthDay, again).await()
    } catch (e: Exception) {
      val error = errorOf(e)
      _state.update { it.copy(day = DayState.Failed(error)) }
      return
    }
    _state.update { s -> s.copy(day = DayState.Ready(monthDay, years, (s.day as? DayState.Ready)?.takeIf { it.monthDay == monthDay && !again }?.photos)) }
    val photos = try {
      hub.dayPhotos(monthDay, years)
    } catch (e: Exception) {
      errorOf(e)
      DayPhotos(emptyList(), emptyList(), null, null)
    }
    _state.update { s -> s.copy(day = (s.day as? DayState.Ready)?.copy(photos = photos) ?: s.day) }
  }

  private suspend fun loadCount(queue: CleanupQueue) {
    val said = hub.countOf(queue)
    _state.update { it.copy(counts = it.counts + (queue to said)) }
    val cover = hub.coverOf(queue, said)
    if (cover != null) _state.update { it.copy(covers = it.covers + (queue to cover)) }
  }
}
