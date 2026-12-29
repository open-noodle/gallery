package de.opennoodle.gallery.core.rest.cleanup

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SeriesState(
  val queue: CleanupQueue,
  val load: Load = Load.Loading,
  /** Every series loaded, in the server's order, decided or not. */
  val series: List<CleanupSeries> = emptyList(),
  val marks: SeriesMarks = SeriesMarks(queue == CleanupQueue.Duplicates),
  val canUndo: Boolean = false,
  val restored: Boolean = false,
  val hasMore: Boolean = false,
  val loadingMore: Boolean = false,
  val applying: ApplyProgress? = null,
  /** Bursts: the server's count, for the title. Duplicates arrive whole, so what is loaded is all there is. */
  val count: QueueCount? = null,
) {
  val isDuplicates: Boolean get() = queue == CleanupQueue.Duplicates
  val isReady: Boolean get() = load == Load.Ready

  /** The deck's order: what has no decision, not even a skip. */
  val undecided: List<CleanupSeries> get() = series.filter { it.id !in marks.decisions }

  /** Gone through, skips included. */
  val decided: Int get() = series.count { it.id in marks.decisions }

  val total: Int get() = maxOf(series.size, count?.count ?: 0)

  /** What Done counts and Apply sends. */
  val pending: Int get() = series.count(marks::isPending)

  /** The frames applying would trash. */
  val toTrash: List<CleanupPhoto> get() = series.filter(marks::isPending).flatMap { s -> s.photos.filter { !marks.willKeep(s, it.id) } }
}

/**
 * One Bursts or Duplicates session (`library_cleanup_series.provider.dart`). Like every cleanup it collects marks until Done → Apply,
 * keeps them on the phone, and steps back one series decision at a time; a skip marks nothing.
 *
 * Applying sends what the web sends: Bursts commit every applied series' keep and trash ids (`POST /cleanup/commit`, chunked) and stack
 * the "Stack instead" ones; Duplicates resolve the applied groups (`POST /duplicates/resolve`, at most [RESOLVE_BATCH] a request) and
 * dismiss each "Not duplicates" group. The shared-space lookup and the confirmation come first, as for every trash commit.
 */
class SeriesSession(
  val queue: CleanupQueue,
  private val scope: CoroutineScope,
  private val server: CleanupServer,
  private val actions: CleanupActions,
  private val store: MarksStore,
  user: RemoteId,
  private val trashEnabled: () -> Boolean,
  /** The session was refused the duplicates (403): the overview then shows no Duplicates card. */
  private val onForbidden: () -> Unit = {},
  private val pageSize: Int = CleanupServer.PAGE_SIZE,
  private val prefetch: Int = PhotoSession.PREFETCH,
) {
  init {
    require(queue.isSeries) { "$queue is not a series queue" }
  }

  private val storeKey = MarksStore.queueKey(user, queue)
  private var book = SeriesBook()
  private val _state = MutableStateFlow(SeriesState(queue))
  val state: StateFlow<SeriesState> = _state
  private val isDuplicates = queue == CleanupQueue.Duplicates
  private var cursor: String? = null
  private var generation = 0
  private var loading: Job? = null
  private var paging: Job? = null
  private var beforeApply = emptyList<CleanupSeries>()
  private var appliedDecisions = emptyMap<RemoteId, SeriesDecision>()

  fun start() {
    if (loading == null) loading = scope.launch { load() }
  }

  fun retry() {
    _state.update { it.copy(load = Load.Loading) }
    loading = scope.launch { load() }
  }

  suspend fun settled() {
    start()
    loading?.join()
    while (true) paging?.takeIf { it.isActive }?.join() ?: break
  }

  private suspend fun load() {
    generation++
    cursor = null
    paging = null
    try {
      if (isDuplicates) {
        val groups = server.duplicates()
        _state.update { it.copy(series = groups) }
      } else {
        val counted = scope.async { try { server.count(queue, null) } catch (e: Exception) { errorOf(e); null } }
        _state.update { it.copy(series = emptyList(), hasMore = true) }
        if (!fetchPage()) throw pageError ?: IllegalStateException()
        _state.update { it.copy(count = counted.await()) }
      }
    } catch (e: Exception) {
      val error = errorOf(e)
      if (error == AppError.Forbidden && isDuplicates) onForbidden()
      _state.update { it.copy(load = Load.Failed(error), loadingMore = false) }
      return
    }
    val saved = store.loadSeries(storeKey)
    if (saved != null) {
      var pages = 1
      while (pages < MAX_RESTORE_PAGES && state.value.hasMore) {
        val loaded = state.value.series.mapTo(HashSet()) { it.id }
        if (saved.decided.keys.all { it in loaded }) break
        if (!fetchPage()) break
        pages++
      }
      val ids = state.value.series.mapTo(HashSet()) { it.id }
      val frames = state.value.series.flatMapTo(HashSet()) { s -> s.photos.map { it.id } }
      saved.retainWhere({ it in ids }, { it in frames })
      book = saved
    }
    _state.update { it.copy(load = Load.Ready) }
    changed(restored = !book.isEmpty)
  }

  private var pageError: Exception? = null

  private suspend fun fetchPage(): Boolean {
    val asked = generation
    _state.update { it.copy(loadingMore = true) }
    val page = try {
      server.page(queue, cursor, pageSize, null)
    } catch (e: Exception) {
      errorOf(e)
      pageError = e
      _state.update { it.copy(loadingMore = false) }
      return false
    }
    if (asked != generation) return false
    cursor = page.nextCursor
    _state.update { s ->
      val have = s.series.mapTo(HashSet()) { it.id }
      s.copy(series = s.series + page.groups.filter { it.id !in have }, hasMore = page.nextCursor != null, loadingMore = false)
    }
    return true
  }

  fun loadMore(): Job? {
    paging?.takeIf { it.isActive }?.let { return it }
    if (isDuplicates || !state.value.hasMore) return null
    return scope.launch { do { if (!fetchPage()) break } while (wantsMore()) }.also { paging = it }
  }

  private fun wantsMore() = state.value.let { !isDuplicates && it.isReady && it.hasMore && it.undecided.size <= prefetch }

  private fun changed(restored: Boolean? = null) {
    _state.update {
      it.copy(marks = SeriesMarks(isDuplicates, book.decided, book.frameMarks, book.insteadOn), canUndo = book.canUndo, restored = restored ?: it.restored)
    }
    persist()
    if (wantsMore() && !state.value.loadingMore) loadMore()
  }

  private var unsaved: SeriesBook? = null
  private var saving: Job? = null

  /** Kept on the phone in the order the marks changed. */
  private fun persist(): Job {
    unsaved = SeriesBook.fromJson(book.toJson())
    saving?.takeIf { it.isActive }?.let { return it }
    return scope.launch {
      while (true) {
        val next = unsaved ?: break
        unsaved = null
        store.saveSeries(storeKey, next)
      }
    }.also { saving = it }
  }

  private fun find(id: RemoteId) = state.value.series.firstOrNull { it.id == id }

  private fun seriesOf(frame: RemoteId) = state.value.series.firstOrNull { s -> s.photos.any { it.id == frame } }

  /** A tap on the big frame or a thumbnail. */
  fun flip(series: RemoteId, frame: RemoteId) {
    val s = find(series) ?: return
    book.flip(s, frame)
    reconsider(s)
  }

  /** The details sheet's Keep or Trash on one frame. */
  fun setFrame(frame: RemoteId, keep: Boolean) {
    val s = seriesOf(frame) ?: return
    book.setFrame(s, frame, keep)
    reconsider(s)
  }

  fun pick(series: RemoteId, pick: SeriesPick) {
    val s = find(series) ?: return
    book.pick(s, pick)
    reconsider(s)
  }

  /** A series already applied whose selection changed is applied as it now stands, or taken back when that is refused. */
  private fun reconsider(series: CleanupSeries) {
    if (book.decided[series.id]?.isPending == true) {
      book.redecide(series.id, SeriesMarks(isDuplicates, book.decided, book.frameMarks, book.insteadOn).decisionFor(series))
    }
    changed()
  }

  /** The primary button or a swipe right. False, and nothing marked, for a duplicate group with every copy marked for trash. */
  fun applySeries(series: RemoteId): Boolean {
    val s = find(series) ?: return false
    val decision = state.value.marks.copy(frames = book.frameMarks, instead = book.insteadOn).decisionFor(s) ?: return false
    book.decide(series, decision)
    changed()
    return true
  }

  /** A swipe up on a burst: stacked whatever its frames say. Duplicates have none. */
  fun stackSeries(series: RemoteId): Boolean {
    if (isDuplicates || find(series) == null) return false
    book.stack(series)
    changed()
    return true
  }

  fun skip(series: RemoteId) {
    if (find(series) == null) return
    book.decide(series, SeriesDecision.Skip)
    changed()
  }

  /** Every loaded series with nothing pending, on its suggestion and applied, as one step. */
  fun keepSuggestionForAll() {
    val open = state.value.series.filter { !state.value.marks.isPending(it) }
    book.decideMany(open.map { it.id }, SeriesDecision.AsSet, open.associate { s -> s.id to s.photos.map { it.id } })
    changed()
  }

  fun undo() {
    if (book.undo().isNotEmpty()) changed()
  }

  /** The list's applied button pressed again: the series is open again, its selection as it was. */
  fun takeBack(series: RemoteId) {
    if (book.decided[series] == null) return
    book.decideMany(listOf(series), SeriesDecision.AsSet)
    book.redecide(series, null)
    changed()
  }

  fun discard() {
    book.clear()
    changed(restored = false)
  }

  /** "Review the N first": a tap keeps a frame instead. */
  fun rescue(frame: RemoteId) = setFrame(frame, keep = true)

  suspend fun apply(confirm: Confirm? = null): ApplyResult {
    // Asked again while one asks or commits (a second tap, Apply from the close guard): nothing more is done.
    if (state.value.applying != null) return ApplyResult(ApplyStatus.Cancelled)
    // From before the question, so that a second apply cannot slip in while the lookup or the user answers.
    _state.update { it.copy(applying = ApplyProgress(0, 0)) }
    val marks = state.value.marks
    val decided = state.value.series.filter(marks::isPending)
    val keep = ArrayList<RemoteId>()
    val trash = ArrayList<RemoteId>()
    val stacks = ArrayList<CleanupSeries>()
    val resolve = ArrayList<ResolveGroup>()
    val dismiss = ArrayList<CleanupSeries>()
    for (s in decided) {
      val kept = s.photos.filter { marks.willKeep(s, it.id) }.map { it.id }
      val trashed = s.photos.filter { !marks.willKeep(s, it.id) }.map { it.id }
      when (marks.decisions.getValue(s.id)) {
        SeriesDecision.Stack -> stacks += s
        SeriesDecision.Dismiss -> dismiss += s
        SeriesDecision.Skip -> Unit
        SeriesDecision.AsSet -> {
          trash += trashed
          if (isDuplicates) resolve += ResolveGroup(s.id, kept, trashed) else keep += kept
        }
      }
    }
    val refused = try {
      server.confirmTrash(trash, trashEnabled(), confirm)
    } catch (e: Throwable) {
      _state.update { it.copy(applying = null) }
      throw e
    }
    if (refused != null) {
      _state.update { it.copy(applying = null) }
      return refused
    }

    val keepChunks = keep.chunks()
    val trashChunks = trash.chunks()
    val commits = if (isDuplicates) 0 else maxOf(keepChunks.size, trashChunks.size)
    val batches = resolve.chunked(RESOLVE_BATCH)
    val total = commits + stacks.size + batches.size + dismiss.size
    val applied = LinkedHashSet<RemoteId>()
    val appliedSeries = LinkedHashSet<RemoteId>()
    val trashed = ArrayList<RemoteId>()
    val skipped = ArrayList<Skipped>()
    var done = 0
    var kept = 0
    var failure: AppError? = null
    _state.update { it.copy(applying = ApplyProgress(0, total)) }
    fun step() {
      done++
      _state.update { it.copy(applying = ApplyProgress(done, total)) }
    }
    try {
      for (i in 0 until commits) {
        val k = keepChunks.getOrElse(i) { emptyList() }
        val t = trashChunks.getOrElse(i) { emptyList() }
        val answer = server.commit(CleanupQueue.Bursts, t, emptyList(), k)
        trashed += answer.trashed
        skipped += answer.skipped
        kept += answer.kept
        applied += k + t
        step()
      }
      for (s in decided) if (!isDuplicates && s.photos.all { it.id in applied }) appliedSeries += s.id
      for (s in stacks) {
        // The suggested frame first, so that it is the stack's cover (the web's `onStack`).
        val order = s.photos.filter { it.id in s.suggested } + s.photos.filter { it.id !in s.suggested }
        actions.stack(order.map { it.id })?.let { throw de.opennoodle.gallery.core.model.AppException(it) }
        appliedSeries += s.id
        applied += s.photos.map { it.id }
        kept += s.photos.size
        step()
      }
      for (batch in batches) {
        val answer = resolve(batch)
        for (g in batch) if (g.id in answer.resolved || g.id in answer.gone) {
          appliedSeries += g.id
          applied += g.keep + g.trash
          // Not what is only gone: another device may have decided it, and Undo is for what this one trashed.
          if (g.id in answer.resolved) {
            trashed += g.trash
            kept += g.keep.size
          }
        }
        step()
        answer.failure?.let { throw it }
      }
      for (s in dismiss) {
        server.dismiss(s.id)
        appliedSeries += s.id
        applied += s.photos.map { it.id }
        kept += s.photos.size
        step()
      }
    } catch (e: Exception) {
      failure = errorOf(e)
    }
    if (applied.isNotEmpty()) actions.changed()
    val settled = decided.filter { it.id in appliedSeries }
    beforeApply = state.value.series
    appliedDecisions = settled.associate { it.id to marks.decisions.getValue(it.id) }
    book.settle(settled)
    _state.update { s ->
      s.copy(series = s.series.filter { it.id !in appliedSeries }, applying = null, count = s.count?.let { c -> c.copy(count = (c.count - settled.size).coerceAtLeast(0)) })
    }
    changed()
    return ApplyResult(
      if (failure == null) ApplyStatus.Applied else ApplyStatus.Failed, trashed, 0, kept, skipped, applied, done, total, failure,
      undoable = trashEnabled() && trashed.isNotEmpty(),
    )
  }

  /** What became of a request's groups. [gone]: the server has them no more, without having said that it resolved them now. */
  private class Resolved(val resolved: Set<RemoteId>, val gone: Set<RemoteId>, val failure: Exception?)

  /**
   * Sends [batch]. When not all of it is answered as resolved, the server's list says which groups are done all the same: it works
   * through a request to the end after the answer is lost, and a group may have been resolved elsewhere. An older server refuses a whole
   * request that names one of those, so what is left is then sent once more.
   */
  private suspend fun resolve(batch: List<ResolveGroup>): Resolved {
    var failure: Exception? = null
    val resolved = try {
      server.resolve(batch)
    } catch (e: Exception) {
      errorOf(e)
      failure = e
      emptySet()
    }
    val open = batch.filter { it.id !in resolved }
    if (open.isEmpty()) return Resolved(resolved, emptySet(), null)
    val unresolved = failure ?: de.opennoodle.gallery.core.model.AppException(AppError.Validation(null))
    val listed = try {
      server.duplicates().mapTo(HashSet()) { it.id }
    } catch (e: Exception) {
      errorOf(e)
      return Resolved(resolved, emptySet(), unresolved)
    }
    val (left, done) = open.partition { it.id in listed }
    val gone = done.mapTo(HashSet()) { it.id }
    if (left.isEmpty()) return Resolved(resolved, gone, null)
    if (failure == null || errorOf(failure) !is AppError.Validation || gone.isEmpty()) return Resolved(resolved, gone, unresolved)
    val again = resolve(left)
    return Resolved(again.resolved, gone + again.gone, again.failure)
  }

  /**
   * The message's Undo: exactly the ids the server trashed. A burst comes back with only its restored frames, while it still has two (the
   * web's `restoreGroups`); duplicate groups come back only once the server finds them again.
   */
  suspend fun restoreTrashed(result: ApplyResult): List<RemoteId> {
    if (!result.undoable) return emptyList()
    if (actions.restore(result.trashed) != null) return emptyList()
    if (isDuplicates) return result.trashed
    val back = result.trashed.toSet()
    _state.update { s ->
      val present = s.series.associateBy { it.id }
      val before = beforeApply.mapTo(HashSet()) { it.id }
      val series = beforeApply.mapNotNull { item ->
        present[item.id] ?: if (item.id in appliedDecisions) item.onlyFrames(back) else null
      } + s.series.filter { it.id !in before }
      s.copy(series = series)
    }
    return result.trashed
  }

  companion object {
    /** The most groups one resolve request carries. The server resolves them one after the other before it answers. */
    const val RESOLVE_BATCH = 10
    private const val MAX_RESTORE_PAGES = 100
  }
}
