package de.opennoodle.gallery.core.rest.cleanup

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface Load {
  data object Loading : Load

  data object Ready : Load

  data class Failed(val error: AppError) : Load
}

/** One year of a rewind: the photos still to decide, and how many the year holds in all. */
data class RewindPart(val year: Int, val count: Int, val photos: List<CleanupPhoto>)

/** Which session: the rewind of one date ([monthDay] is month*100+day), or one of the photo queues. */
data class SessionKey(val queue: CleanupQueue, val monthDay: Int? = null) {
  init {
    require((queue == CleanupQueue.Rewind) == (monthDay != null)) { "a rewind has a date, a queue none" }
    require(!queue.isSeries) { "$queue is a series queue" }
  }
}

/** What a session shows. The rewind and every photo queue have the same shape, which is what lets them share one screen. */
data class SessionState(
  val key: SessionKey,
  val load: Load = Load.Loading,
  /** In deck order: the rewind's years newest first, or the queue's pages so far. */
  val photos: List<CleanupPhoto> = emptyList(),
  val years: List<RewindPart> = emptyList(),
  /** Rewind: decided on an earlier visit (`kept`), counted as done. */
  val alreadyDone: Int = 0,
  val marks: Map<RemoteId, Mark> = emptyMap(),
  val canUndo: Boolean = false,
  /** Marks were found kept on the phone ("Restored your marks"). */
  val restored: Boolean = false,
  val hasMore: Boolean = false,
  val loadingMore: Boolean = false,
  val pagingError: AppError? = null,
  val applying: ApplyProgress? = null,
  val filters: CleanupFilters? = null,
  /** A queue's count with its filters, for "Blurry · 12 of 87". */
  val count: QueueCount? = null,
) {
  val queue: CleanupQueue get() = key.queue
  val isReady: Boolean get() = load == Load.Ready
  val pending: Int get() = marks.size

  fun count(mark: Mark) = marks.values.count { it == mark }

  val undecided: List<CleanupPhoto> get() = photos.filter { it.id !in marks }

  /** "16 of 42", counting what was decided on an earlier visit. */
  val decided: Int get() = alreadyDone + photos.count { it.id in marks }

  val total: Int get() = alreadyDone + maxOf(photos.size, count?.count ?: 0)

  fun bytesOf(mark: Mark): Long = photos.filter { marks[it.id] == mark }.sumOf { it.fileSize }

  fun yearOf(photo: RemoteId): Int? = years.firstOrNull { y -> y.photos.any { it.id == photo } }?.year
}

/**
 * One cleanup session for the rewind or a photo queue (`library_cleanup_session.provider.dart`): it loads the photos, builds the marks
 * here (nothing is sent), keeps them on the phone, and applies them when asked.
 *
 * The rewind loads its date's years and each year's photos, newest first, and skips those decided before. A queue pages with a cursor,
 * asking for the next page as [prefetch] undecided cards remain. Marks for photos no longer in the day or queue are dropped on restore.
 * Not thread-safe: called from one thread, which [scope] runs on.
 */
class PhotoSession(
  val key: SessionKey,
  private val scope: CoroutineScope,
  private val server: CleanupServer,
  private val actions: CleanupActions,
  private val store: MarksStore,
  user: RemoteId,
  private val trashEnabled: () -> Boolean,
  filters: CleanupFilters? = null,
  private val saveFilters: (CleanupFilters) -> Unit = {},
  private val onDayCompleted: suspend () -> Unit = {},
  private val pageSize: Int = CleanupServer.PAGE_SIZE,
  private val prefetch: Int = PREFETCH,
  /** The queue screen asks for the count with the filters, for its title; the session alone does not need it. */
  private val withCount: Boolean = true,
) {
  private val storeKey = key.monthDay?.let { MarksStore.rewindKey(user, it) } ?: MarksStore.queueKey(user, key.queue)
  private var book = MarkBook()
  private val _state = MutableStateFlow(SessionState(key, filters = filters?.takeIf { key.queue == CleanupQueue.Blurry || key.queue == CleanupQueue.SpaceHogs }))
  val state: StateFlow<SessionState> = _state

  private var yearOf = HashMap<RemoteId, Int>()
  private var yearList = emptyList<RewindYear>()
  private var cursor: String? = null
  private var generation = 0
  private var loading: Job? = null
  private var paging: Job? = null
  private var beforeApply = emptyList<CleanupPhoto>()

  private val isRewind get() = key.queue == CleanupQueue.Rewind

  /** Begins the first load. */
  fun start() {
    if (loading == null) loading = scope.launch { load() }
  }

  /** Loads again after an error. */
  fun retry() {
    _state.update { it.copy(load = Load.Loading) }
    loading = scope.launch { load() }
  }

  /** Once the session has loaded and no page is in flight. */
  suspend fun settled() {
    start()
    loading?.join()
    while (true) paging?.takeIf { it.isActive }?.join() ?: break
  }

  private suspend fun load() {
    try {
      if (isRewind) loadRewind() else loadQueue()
    } catch (e: Exception) {
      _state.update { it.copy(load = Load.Failed(errorOf(e))) }
    }
  }

  private suspend fun loadRewind() {
    val monthDay = key.monthDay!!
    val years = server.rewindYears(monthDay)
    val lists = coroutineScope { years.map { y -> async { server.rewindPhotos(monthDay, y.year) } }.awaitAll() }
    yearList = years
    yearOf = HashMap()
    var already = 0
    val photos = ArrayList<CleanupPhoto>()
    years.forEachIndexed { i, y ->
      for (photo in lists[i]) {
        if (photo.kept) already++ else {
          yearOf[photo.id] = y.year
          photos += photo
        }
      }
    }
    val restored = restore(photos.map { it.id }.toSet())
    _state.update {
      it.copy(load = Load.Ready, photos = photos, years = parts(photos), alreadyDone = already, marks = book.all, canUndo = book.canUndo, restored = restored)
    }
  }

  private fun parts(photos: List<CleanupPhoto>) = yearList.map { y -> RewindPart(y.year, y.count, photos.filter { yearOf[it.id] == y.year }) }

  private suspend fun restore(present: Set<RemoteId>): Boolean {
    val saved = store.load(storeKey) ?: return false
    saved.retainWhere { it in present }
    book = saved
    if (saved.isEmpty) {
      persist().join()
      return false
    }
    return true
  }

  private suspend fun loadQueue() {
    generation++
    cursor = null
    paging = null
    _state.update { it.copy(photos = emptyList(), hasMore = true, loadingMore = false, pagingError = null) }
    val counted = scope.async { if (withCount) runCatching { server.count(key.queue, state.value.filters) }.getOrNull() else null }
    fetchPage(first = true)
    _state.update { it.copy(count = counted.await()) }
    if (state.value.load is Load.Failed) return
    // Saved marks may belong to photos deeper than the first page: read on until they are all found.
    val saved = store.load(storeKey)
    if (saved != null) {
      var pages = 1
      while (pages < MAX_RESTORE_PAGES && state.value.hasMore) {
        val loaded = state.value.photos.mapTo(HashSet()) { it.id }
        if (saved.all.keys.all { it in loaded }) break
        fetchPage()
        if (state.value.pagingError != null) break
        pages++
      }
      val loaded = state.value.photos.mapTo(HashSet()) { it.id }
      saved.retainWhere { it in loaded }
      book = saved
      persist()
    }
    _state.update { it.copy(load = Load.Ready, marks = book.all, canUndo = book.canUndo, restored = !book.isEmpty) }
    maybeLoadMore()
  }

  /** A failure of the first page is the session's; a later one is [SessionState.pagingError], and what was loaded stays. */
  private suspend fun fetchPage(first: Boolean = false) {
    val asked = generation
    _state.update { it.copy(loadingMore = true, pagingError = null) }
    val page = try {
      server.page(key.queue, cursor, pageSize, state.value.filters)
    } catch (e: Exception) {
      val error = errorOf(e)
      if (asked == generation) _state.update { if (first) it.copy(load = Load.Failed(error), loadingMore = false) else it.copy(loadingMore = false, pagingError = error) }
      return
    }
    if (asked != generation) return
    cursor = page.nextCursor
    _state.update { s ->
      val have = s.photos.mapTo(HashSet()) { it.id }
      s.copy(photos = s.photos + page.items.filter { it.id !in have }, hasMore = page.nextCursor != null, loadingMore = false)
    }
  }

  /** The next page; while one loads, that one. Never throws. */
  fun loadMore(): Job? {
    paging?.takeIf { it.isActive }?.let { return it }
    if (isRewind || !state.value.hasMore) return null
    return scope.launch {
      // A short page can still leave too few cards: go on until there are enough.
      do fetchPage() while (wantsMore())
    }.also { paging = it }
  }

  private fun wantsMore(): Boolean = state.value.let { s -> !isRewind && s.isReady && s.hasMore && s.pagingError == null && s.undecided.size <= prefetch }

  private fun maybeLoadMore() {
    if (wantsMore() && !state.value.loadingMore) loadMore()
  }

  /** Other filters: pages again from the start. The marks stay. */
  suspend fun setFilters(filters: CleanupFilters) {
    saveFilters(filters)
    _state.update { it.copy(filters = filters, load = Load.Loading) }
    generation++
    cursor = null
    paging = null
    _state.update { it.copy(photos = emptyList(), hasMore = true, loadingMore = false, pagingError = null) }
    val counted = scope.async { if (withCount) runCatching { server.count(key.queue, filters) }.getOrNull() else null }
    fetchPage(first = true)
    _state.update { it.copy(count = counted.await()) }
    if (state.value.load !is Load.Failed) {
      _state.update { it.copy(load = Load.Ready) }
      maybeLoadMore()
    }
  }

  private fun changed(restored: Boolean? = null) {
    _state.update { it.copy(marks = book.all, canUndo = book.canUndo, restored = restored ?: it.restored) }
    persist()
    maybeLoadMore()
  }

  private var unsaved: MarkBook? = null
  private var saving: Job? = null

  /** Kept on the phone in the order the marks changed: the newest copy is written last, whatever was being written before. */
  private fun persist(): Job {
    unsaved = MarkBook.fromJson(book.toJson())
    saving?.takeIf { it.isActive }?.let { return it }
    return scope.launch {
      while (true) {
        val next = unsaved ?: break
        unsaved = null
        store.save(storeKey, next)
      }
    }.also { saving = it }
  }

  fun mark(id: RemoteId, mark: Mark) {
    book.mark(id, mark)
    changed()
  }

  fun keep(id: RemoteId) = mark(id, Mark.Keep)

  fun favorite(id: RemoteId) = mark(id, Mark.Favorite)

  fun trash(id: RemoteId) = mark(id, Mark.Trash)

  /** One step, which one undo takes back. */
  fun markMany(ids: Collection<RemoteId>, mark: Mark) {
    book.markMany(ids, mark)
    changed()
  }

  /** The grid's tap. */
  fun cycle(id: RemoteId) {
    book.cycle(id)
    changed()
  }

  /** "Review the N first": a tap keeps a photo instead. */
  fun rescue(id: RemoteId) = mark(id, Mark.Keep)

  /** Photos without a mark, of one rewind [year] or all. */
  fun untouched(year: Int? = null): List<RemoteId> = state.value.let { s -> s.photos.filter { it.id !in s.marks && (year == null || yearOf[it.id] == year) }.map { it.id } }

  /** "Keep all remaining" of a year, or of the whole session. */
  fun keepTheRest(year: Int? = null) = markMany(untouched(year), Mark.Keep)

  fun undo() {
    if (book.undo()) changed()
  }

  /** Throws every mark away, here and on the phone. */
  fun discard() {
    book.clear()
    changed(restored = false)
  }

  /** Commits the marks and stops; the day stays open. Keeps and favourites go too, so any device skips them next time. */
  suspend fun applyAndStop(confirm: Confirm? = null): ApplyResult = apply(completeDay = false, keepRest = false, confirm = confirm)

  /** Rewind only: commits and marks the day reviewed (`completeMonthDay` on the last request only). */
  suspend fun finishDay(keepTheRest: Boolean = false, confirm: Confirm? = null): ApplyResult {
    check(isRewind) { "only a rewind has a day to finish" }
    return apply(completeDay = true, keepRest = keepTheRest, confirm = confirm)
  }

  private suspend fun apply(completeDay: Boolean, keepRest: Boolean, confirm: Confirm?): ApplyResult {
    // Asked again while one asks or commits (a second tap, Apply from the close guard): nothing more is done.
    if (state.value.applying != null) return ApplyResult(ApplyStatus.Cancelled)
    val extraKeep = if (keepRest) untouched() else emptyList()
    val before = book.all
    val order = state.value.photos
    _state.update { it.copy(applying = ApplyProgress(0, 0)) }
    val result = try {
      commit(extraKeep, if (completeDay) key.monthDay else null, confirm)
    } finally {
      _state.update { it.copy(applying = null) }
    }
    if (result.applied.isNotEmpty()) actions.changed()
    val skipped = result.skipped.mapTo(HashSet()) { it.id }
    val keptNow = result.applied.count { (before[it] ?: Mark.Keep) != Mark.Trash && it !in skipped }
    beforeApply = order
    val remaining = order.filter { it.id !in result.applied }
    _state.update { s ->
      s.copy(
        photos = remaining,
        years = if (isRewind) parts(remaining) else s.years,
        alreadyDone = if (isRewind) s.alreadyDone + keptNow else s.alreadyDone,
        count = s.count?.let { c -> c.copy(count = (c.count - result.applied.size).coerceAtLeast(0)) },
        marks = book.all,
        canUndo = book.canUndo,
      )
    }
    if (result.dayCompleted) onDayCompleted()
    maybeLoadMore()
    return result
  }

  /**
   * Mirrors the web's `RewindSession.#send`: chunks of at most [CleanupServer.MAX_IDS] per list, one request per chunk index, and
   * `completeMonthDay` on the last only. A request that fails stops the run: what came before stays applied, the rest stays marked.
   */
  private suspend fun commit(extraKeep: List<RemoteId>, completeMonthDay: Int?, confirm: Confirm?): ApplyResult {
    val trash = book.ids(Mark.Trash)
    val favorite = book.ids(Mark.Favorite)
    val keep = book.ids(Mark.Keep) + extraKeep
    server.confirmTrash(trash, trashEnabled(), confirm)?.let { return it }
    val trashChunks = trash.chunks()
    val favoriteChunks = favorite.chunks()
    val keepChunks = keep.chunks()
    var calls = maxOf(trashChunks.size, favoriteChunks.size, keepChunks.size)
    if (completeMonthDay != null && calls == 0) calls = 1
    val trashed = ArrayList<RemoteId>()
    val skipped = ArrayList<Skipped>()
    val applied = LinkedHashSet<RemoteId>()
    var favorited = 0
    var kept = 0
    var done = 0
    var dayCompleted = false
    var failure: AppError? = null
    _state.update { it.copy(applying = ApplyProgress(0, calls)) }
    try {
      for (i in 0 until calls) {
        val t = trashChunks.getOrElse(i) { emptyList() }
        val f = favoriteChunks.getOrElse(i) { emptyList() }
        val k = keepChunks.getOrElse(i) { emptyList() }
        val last = i == calls - 1
        val answer = server.commit(key.queue, t, f, k, if (last) completeMonthDay else null)
        trashed += answer.trashed
        skipped += answer.skipped
        favorited += answer.favorited
        kept += answer.kept
        applied += t + f + k
        dayCompleted = last && completeMonthDay != null
        done = i + 1
        // On the server now: a retry after a later failure must not send it again.
        book.settle(t + f + k)
        _state.update { it.copy(applying = ApplyProgress(done, calls)) }
      }
    } catch (e: Exception) {
      failure = errorOf(e)
    }
    persist().join()
    return ApplyResult(
      if (failure == null) ApplyStatus.Applied else ApplyStatus.Failed, trashed, favorited, kept, skipped, applied, done, calls, failure,
      undoable = trashEnabled() && trashed.isNotEmpty(), dayCompleted = dayCompleted,
    )
  }

  /**
   * Takes exactly the ids the server trashed back out of the trash and puts them back where they were. With the trash off nothing can be
   * restored: none.
   */
  suspend fun restoreTrashed(result: ApplyResult): List<RemoteId> {
    if (!result.undoable) return emptyList()
    if (actions.restore(result.trashed) != null) return emptyList()
    val back = result.trashed.toSet()
    _state.update { s ->
      val present = s.photos.mapTo(HashSet()) { it.id }
      val before = beforeApply.mapTo(HashSet()) { it.id }
      val photos = beforeApply.filter { it.id in present || it.id in back } + s.photos.filter { it.id !in before }
      s.copy(photos = photos, years = if (isRewind) parts(photos) else s.years, alreadyDone = s.alreadyDone)
    }
    return result.trashed
  }

  companion object {
    /** The deck asks for the next page as this many undecided cards remain. */
    const val PREFETCH = 10
    private const val MAX_RESTORE_PAGES = 100
  }
}
