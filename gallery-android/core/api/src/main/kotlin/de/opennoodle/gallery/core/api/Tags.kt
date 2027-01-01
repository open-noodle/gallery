package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.serialization.Serializable

// The Tags page: every tag of the viewer and of the spaces on their timeline, by its path (`Trips/Ski`). Only the server knows them, so
// the last answer is kept (ServerList) and shown while it cannot be asked.

/** One tag path. Two people may each have a tag of the same path, which is one entry with both ids, the viewer's own first. */
@Serializable
data class TagEntry(
  /** The whole path, `Parent/Child`. */
  val value: String,
  val ids: List<RemoteId>,
  /** Its photos with those of the tags under it; null where the server does not say. */
  val count: Int? = null,
  val cover: RemoteId? = null,
) {
  /** Its last part. */
  val name: String get() = nameOf(value)

  /** The path above it; null at the top. */
  val parent: String? get() = parentOf(value)

  companion object {
    fun nameOf(path: String): String = path.substring(slash(path) + 1)

    fun parentOf(path: String): String? = slash(path).takeIf { it > 0 }?.let { path.substring(0, it) }

    /** A path that begins with a slash is no level of its own. */
    private fun slash(path: String) = path.lastIndexOf('/').takeIf { it > 0 } ?: -1
  }
}

interface TagLists {
  val all: ServerList<List<TagEntry>>

  /** The photos of a tag and of those under it. [ids] are asked by where [all] does not know the path. */
  fun photos(tag: String, ids: List<RemoteId>): ServerList<List<RemoteId>>

  companion object {
    const val TOPIC = "tags"
  }
}

/** A tag's photos as a timeline, which [TagTimelines] shows. */
data class TagScope(val path: String, val ids: List<RemoteId>) {
  val scope: TimelineScope.Other get() = TimelineScope.Other(KIND, "${ids.joinToString(",")}/$path")

  companion object {
    const val KIND = "tag"

    fun of(scope: TimelineScope.Other): TagScope? {
      val slash = scope.argument.indexOf('/')
      if (scope.kind != KIND || slash < 0) return null
      return TagScope(scope.argument.substring(slash + 1), scope.argument.substring(0, slash).split(',').mapNotNull(RemoteId::parse))
    }
  }
}

/** Tags' photos: those the server names, as they are here. What was drawn stays until what it names now is there. */
class TagTimelines(private val work: CoroutineScope, private val port: () -> TimelinePort, private val lists: () -> TagLists) : TimelineProvider {
  override fun open(scope: TimelineScope.Other): TimelineSource? =
    TagScope.of(scope)?.let { tag -> Named(scope, work, port(), lists().photos(tag.path, tag.ids)) }

  @OptIn(ExperimentalCoroutinesApi::class)
  private class Named(
    override val scope: TimelineScope, private val work: CoroutineScope, private val port: TimelinePort, private val names: ServerList<List<RemoteId>>,
  ) : TimelineSource {
    private val job = SupervisorJob(work.coroutineContext[Job])
    private val drawn = MutableStateFlow<TimelineSource?>(null)

    override val capabilities = setOf(TimelineCapability.Days)

    override val state: StateFlow<TimelineState> = channelFlow {
      try {
        names.state.map { it.value }.distinctUntilChanged().collectLatest { ids ->
          if (ids == null) {
            drawn.value?.close()
            drawn.value = null
            names.state.collect { said -> send(said.error?.takeIf { said.isMissing }?.let { TimelineState.Failed(AppException(it)) } ?: TimelineState.Loading) }
            return@collectLatest
          }
          val next = port.open(TimelineScope.RemoteAssets(ids)) ?: return@collectLatest
          try {
            next.state.collect { now ->
              if (drawn.value !== next) {
                if (now == TimelineState.Loading && drawn.value != null) return@collect
                drawn.value?.close()
                drawn.value = next
              }
              send(now)
            }
          } finally {
            if (drawn.value !== next) next.close()
          }
        }
      } finally {
        drawn.value?.close()
        drawn.value = null
      }
    }.stateIn(work + job, SharingStarted.WhileSubscribed(KEPT_MS), TimelineState.Loading)

    override val changes: Flow<RowChange> = drawn.filterNotNull().flatMapLatest { it.changes }

    override suspend fun details(rows: Collection<RowKey>): List<AssetDetails> = drawn.value?.details(rows).orEmpty()

    override suspend fun stack(stack: RemoteId): List<AssetDetails> = drawn.value?.stack(stack).orEmpty()

    override fun marks(rows: List<RowKey>): Flow<List<TileMarks>> = drawn.filterNotNull().flatMapLatest { it.marks(rows) }

    override fun refresh() {
      drawn.value?.refresh()
      (work + job).launch { names.refresh() }
    }

    override fun close() = job.cancel()
  }

  private companion object {
    /** Through a turn of the window. */
    const val KEPT_MS = 5_000L
  }
}
