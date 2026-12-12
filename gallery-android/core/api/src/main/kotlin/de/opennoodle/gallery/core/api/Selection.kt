package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlin.time.Duration.Companion.milliseconds

/** [version] changes with every change of what is selected. */
class SelectionState(
  val version: Long,
  val size: Int,
  /** In the order they were selected. Those of rows just selected follow a moment later, see [isComplete]. */
  val facts: List<AssetFacts>,
  /** Selected photos that have left the timeline since the user was last told. */
  val vanished: Int,
) {
  val isEmpty: Boolean get() = size == 0

  /** Everything is known that actions depend on. */
  val isComplete: Boolean get() = facts.size == size

  /** Null is the phone's own. */
  val owners: Map<RemoteId?, Int> by lazy(LazyThreadSafetyMode.PUBLICATION) { facts.groupingBy { it.owner }.eachCount() }
  val kinds: Map<AssetKind, Int> by lazy(LazyThreadSafetyMode.PUBLICATION) { facts.groupingBy { it.kind }.eachCount() }

  companion object {
    val Empty = SelectionState(0, 0, emptyList(), 0)
  }
}

enum class Selected { None, Some, All }

/** A selection a screen keeps over the death of its process. [file] holds the [rows] when they are many. */
@Serializable
data class SavedSelection(val scope: TimelineScope, val account: AccountKey?, val rows: List<RowKey>, val file: String? = null)

/**
 * The photos selected in [source]. They are rows, so they stay selected when the timeline is read anew, or when one is uploaded
 * meanwhile; those another row continues go on as that. What leaves the timeline leaves the selection, and the user is told.
 *
 * [fixed] photos can be neither selected nor deselected: those already in an album that photos are picked for. [scope] ends with
 * the selection, and not with one shape of its screen.
 */
class Selection(
  private val scope: CoroutineScope,
  private val source: TimelineSource,
  private val account: AccountKey?,
  private val files: SelectionFiles? = null,
  private val fixed: Set<RowKey> = emptySet(),
  restored: SavedSelection? = null,
  private val onFailure: (Throwable) -> Unit = {},
) {
  private val lock = Any()
  private val order = LinkedHashMap<RowKey, AssetFacts?>()
  private val keys = RowKeys()
  private val unread = LinkedHashSet<RowKey>()

  /** Rows of a saved selection that no snapshot has shown yet. */
  private val expected = HashSet<RowKey>()

  /** An action is taking them away, so the user knows. */
  private val leaving = HashSet<RowKey>()
  private var latest: IndexSnapshot? = null
  private var vanished = 0
  private var changed = false
  private var version = 0L
  private val name = restored?.file ?: files?.newName()
  private val toRead = Channel<Unit>(Channel.CONFLATED)

  private val current = MutableStateFlow(SelectionState.Empty)
  val state: StateFlow<SelectionState> = current.asStateFlow()

  init {
    if (restored != null && restored.scope == source.scope && restored.account == account) {
      restored.file?.let { file -> scope.launch { files?.read(file)?.let(::restore) } } ?: restore(restored.rows)
    }
    scope.launch { source.state.filterIsInstance<TimelineState.Ready>().collect { update(it.snapshot) } }
    scope.launch { toRead.receiveAsFlow().collect { readFacts() } }
    if (files != null) scope.launch {
      state.drop(1).collectLatest {
        delay(WRITE_AFTER)
        flush()
      }
    }
  }

  fun contains(snapshot: IndexSnapshot, position: Int): Boolean =
    synchronized(lock) { keys.contains(snapshot.keyHigh(position), snapshot.keyLow(position)) }

  operator fun contains(row: RowKey): Boolean = synchronized(lock) { row in keys }

  fun toggle(snapshot: IndexSnapshot, position: Int) = change {
    val key = snapshot.key(position)
    if (key in keys) deselect(key) else select(key)
    settleAgainst(snapshot)
  }

  fun set(snapshot: IndexSnapshot, positions: IntRange, selected: Boolean) = change {
    for (position in positions) if (selected) select(snapshot.key(position)) else deselect(snapshot.key(position))
    settleAgainst(snapshot)
  }

  /** A section, a day or a month from its heading: selects what is not selected yet, or nothing is left of it. */
  fun toggle(snapshot: IndexSnapshot, positions: IntRange) =
    set(snapshot, positions, selected = selected(snapshot, positions) != Selected.All)

  /** What a heading shows. [fixed] photos do not count. */
  fun selected(snapshot: IndexSnapshot, positions: IntRange): Selected = synchronized(lock) {
    if (keys.size == 0) return Selected.None
    var here = 0
    var all = 0
    for (position in positions) {
      if (fixed.isNotEmpty() && snapshot.key(position) in fixed) continue
      all++
      if (keys.contains(snapshot.keyHigh(position), snapshot.keyLow(position))) here++
    }
    if (here == 0) Selected.None else if (here == all) Selected.All else Selected.Some
  }

  /** Selects [positions] and returns those that were not yet. */
  internal fun add(snapshot: IndexSnapshot, positions: IntRange): List<RowKey> = change {
    positions.mapNotNull { position -> snapshot.key(position).takeIf(::select) }.also { settleAgainst(snapshot) }
  }

  internal fun remove(rows: Collection<RowKey>) = change { rows.forEach(::deselect) }

  fun clear() = change {
    order.clear()
    keys.clear()
    unread.clear()
    expected.clear()
    leaving.clear()
    vanished = 0
    changed = true
  }

  /** An action is about to take [assets] out of the timeline. Until it [settled] nobody is told that they went. */
  fun leaves(assets: Collection<RemoteId>) {
    val ids = assets.toSet()
    synchronized(lock) { for ((row, facts) in order) if (facts?.ref?.remote in ids) leaving += row }
  }

  /** The action is through: what it did is no longer selected, what failed still is. */
  fun settled(done: Collection<RemoteId>) = change {
    val ids = done.toSet()
    for (row in order.filterValues { it?.ref?.remote in ids }.keys.toList()) deselect(row)
    leaving.clear()
  }

  /** The user has been told. */
  fun acknowledgeVanished() = change {
    changed = changed || vanished != 0
    vanished = 0
  }

  /** For the state a screen keeps. */
  fun save(): SavedSelection = synchronized(lock) {
    if (name == null || order.size <= INLINE) SavedSelection(source.scope, account, order.keys.toList())
    else SavedSelection(source.scope, account, emptyList(), name)
  }

  /**
   * Writes a large selection now, as when the app is left. One at a time, each with the selection as it is when its turn comes: a
   * write of a moment ago that ends after a newer one would put back what the newer one took away.
   */
  suspend fun flush() {
    val files = files ?: return
    writing.withLock {
      val rows = synchronized(lock) { order.keys.toList() }
      try {
        if (rows.size > INLINE) files.write(name!!, rows) else files.delete(name!!)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        onFailure(e)
      }
    }
  }

  private val writing = Mutex()

  private fun restore(rows: List<RowKey>) = change {
    for (row in rows) if (select(row)) expected += row
    latest?.let(::leaveOut)
  }

  private fun update(snapshot: IndexSnapshot) = change {
    latest = snapshot
    leaveOut(snapshot)
    // A favorite, a visibility or an upload may have changed under any of them.
    unread += order.keys
  }

  /** The screen may be a snapshot behind: what it shows can be gone already. */
  private fun settleAgainst(snapshot: IndexSnapshot) {
    val now = latest
    if (now != null && now !== snapshot && now.version > snapshot.version) leaveOut(now)
  }

  private fun leaveOut(snapshot: IndexSnapshot) {
    if (order.isEmpty()) return
    val here = KeySet(snapshot)
    val gone = order.keys.filter { !here.contains(it) }
    expected.removeAll { here.contains(it) }
    if (gone.isEmpty()) return
    val next = snapshot.successors.of(gone.toSet())
    // A source that loads more may not have come to it yet.
    val mayCome = TimelineCapability.LoadsMore in source.capabilities
    for (row in gone) {
      if (row in expected && mayCome) continue
      val successor = next[row]?.takeIf(here::contains)
      deselect(row)
      when {
        successor != null -> select(successor)
        row !in leaving -> vanished++.also { changed = true }
      }
    }
  }

  private fun select(row: RowKey): Boolean {
    if (row in fixed || !keys.add(row)) return false
    order[row] = null
    unread += row
    changed = true
    return true
  }

  private fun deselect(row: RowKey) {
    if (!keys.remove(row)) return
    order.remove(row)
    unread.remove(row)
    expected.remove(row)
    changed = true
  }

  private fun <T> change(block: () -> T): T = synchronized(lock) {
    val result = block()
    if (changed) publish()
    changed = false
    if (unread.isNotEmpty()) toRead.trySend(Unit)
    result
  }

  private fun publish() {
    current.value = SelectionState(++version, order.size, order.values.filterNotNull(), vanished)
  }

  private suspend fun readFacts() {
    while (true) {
      val batch = synchronized(lock) { unread.take(BATCH).also { unread.removeAll(it.toSet()) } }
      if (batch.isEmpty()) return
      val read = try {
        source.details(batch)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        // The next change of the timeline asks again.
        onFailure(e)
        return
      }
      synchronized(lock) {
        var news = false
        for (facts in read.map { it.facts() }) {
          val row = facts.ref.row
          if (row !in keys || order[row]?.isSame(facts) == true) continue
          order[row] = facts
          news = true
        }
        if (news) publish()
      }
    }
  }

  private companion object {
    const val INLINE = 200
    const val BATCH = 500
    val WRITE_AFTER = 300.milliseconds
  }
}

/** Selecting by dragging. The view says which photo the finger is on, in the snapshot it shows, and scrolls at the edges. */
class DragSelection(private val selection: Selection) {
  private var anchor: RowKey? = null
  private var at = 0

  /** What this drag selected, and nothing that was before. */
  private val added = LinkedHashSet<RowKey>()

  val isActive: Boolean get() = anchor != null

  fun begin(snapshot: IndexSnapshot, position: Int) {
    anchor = snapshot.key(position)
    at = position
    added.clear()
    cover(snapshot, position)
  }

  /** Selects from where the drag began up to [position]; what it selected beyond that is let go of. */
  fun moveTo(snapshot: IndexSnapshot, position: Int) {
    if (anchor != null && position in 0 until snapshot.size) cover(snapshot, position)
  }

  fun end() {
    anchor = null
    added.clear()
  }

  /** As if the drag had not been. */
  fun cancel() {
    selection.remove(added)
    end()
  }

  private fun cover(snapshot: IndexSnapshot, position: Int) {
    val from = anchorIn(snapshot)
    val range = minOf(from, position)..maxOf(from, position)
    val covered = range.mapTo(HashSet()) { snapshot.key(it) }
    val left = added.filter { it !in covered }
    if (left.isNotEmpty()) {
      added.removeAll(left.toSet())
      selection.remove(left)
    }
    added += selection.add(snapshot, range)
  }

  /** Where the photo the drag began on is now, or what moved into its place. */
  private fun anchorIn(snapshot: IndexSnapshot): Int {
    val row = anchor!!
    if (at < snapshot.size && snapshot.key(at) == row) return at
    val found = snapshot.positionOf(row).let { if (it >= 0) it else snapshot.successors.of(row)?.let(snapshot::positionOf) ?: -1 }
    return (if (found >= 0) found else minOf(at, snapshot.size - 1)).also { at = it }
  }
}
