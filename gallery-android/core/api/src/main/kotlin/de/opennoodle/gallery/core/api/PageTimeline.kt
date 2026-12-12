package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn

/**
 * The timeline a page's grid draws: the page's [own], or one shown in its place, such as a search of the page (search spec D1).
 * The grid, its pictures and the page's chrome stay; only the photos change. What was drawn stays until the newly shown timeline
 * has its first answer, so the page's photos stay while a search is asked, and a search's last answer while the next is.
 * Details and marks are asked of the timeline whose photos are drawn.
 *
 * Closing it closes [own]; whoever opened a timeline shown here closes that one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PageTimeline(val own: TimelineSource, work: CoroutineScope, private val closed: () -> Unit = {}) : TimelineSource {
  private val shown = MutableStateFlow(own)

  /** The timeline whose photos are drawn. */
  @Volatile private var drawn: TimelineSource = own

  private val _instead = MutableStateFlow<TimelineSource?>(null)

  /** The timeline shown in place of the page's own, or null. */
  val instead: StateFlow<TimelineSource?> = _instead.asStateFlow()

  override val scope: TimelineScope get() = own.scope
  override val capabilities: Set<TimelineCapability> get() = drawn.capabilities

  override val state: StateFlow<TimelineState> = channelFlow {
    var last: TimelineState? = null
    shown.collectLatest { source ->
      source.state.collect { now ->
        // A timeline that has nothing yet leaves what was drawn.
        if (now is TimelineState.Loading && last is TimelineState.Ready) return@collect
        drawn = source
        last = now
        send(now)
      }
    }
  }.stateIn(work, SharingStarted.WhileSubscribed(), own.state.value)

  override val changes: Flow<RowChange> = shown.flatMapLatest { it.changes }

  /** Shows [other] in place of the page's own photos; null shows them again. */
  fun show(other: TimelineSource?) {
    shown.value = other ?: own
    _instead.value = other
  }

  override suspend fun details(rows: Collection<RowKey>): List<AssetDetails> = drawn.details(rows)

  override suspend fun stack(stack: RemoteId): List<AssetDetails> = drawn.stack(stack)

  override fun marks(rows: List<RowKey>): Flow<List<TileMarks>> = drawn.marks(rows)

  override fun refresh() = shown.value.refresh()

  override suspend fun loadMore() = drawn.loadMore()

  override fun close() {
    own.close()
    closed()
  }
}
