package de.opennoodle.gallery.feature.folders

import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.FolderLists
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.ServerList
import de.opennoodle.gallery.core.api.ServerListState
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import java.time.Instant

val NOW: Long = Instant.parse("2026-12-01T12:00:00Z").toEpochMilli()

fun id(n: Int) = RemoteId(0, n.toLong())

class FakeList<T>(value: T? = null) : ServerList<T> {
  val current = MutableStateFlow(if (value == null) ServerListState() else ServerListState(value, NOW))
  var refreshed = 0
  override val state: StateFlow<ServerListState<T>> = current
  val isLookedAt: Boolean get() = current.subscriptionCount.value > 0

  override suspend fun refresh(): AppError? {
    refreshed++
    return null
  }

  override suspend fun loadMore(): AppError? = null
  override suspend fun patch(change: (T) -> T) = Unit

  fun set(value: T) {
    current.value = ServerListState(value, NOW)
  }

  fun missing(error: AppError = AppError.Unreachable) {
    current.value = ServerListState(error = error)
  }

  fun stale(value: T, since: Long, error: AppError? = AppError.Unreachable) {
    current.value = ServerListState(value, since, error = error)
  }
}

class FakeFolders(paths: List<String>? = null) : FolderLists {
  override val paths = FakeList(paths)
  val folders = HashMap<String, FakeList<List<RemoteId>>>()
  var agains = 0

  override fun photos(folder: String): FakeList<List<RemoteId>> = folders.getOrPut(folder) { FakeList() }
  override fun again() {
    agains++
  }
}

class FakeSettings(value: AppSettings = AppSettings()) : AppSettingsPort {
  override val state = MutableStateFlow(value)
  override fun change(edit: (AppSettings) -> AppSettings) {
    state.value = edit(state.value)
  }
}

fun snapshot(size: Int) = IndexSnapshot(
  1, size, null, LongArray(size) { size - it.toLong() }, IntArray(size) { 20_000 - it / 3 }, IntArray(size) { 0xFF000000.toInt() or (it * 7919 and 0xFFFFFF) }, IntArray(size) { 32 },
  IntArray((size + 2) / 3) { it * 3 },
)

fun details(row: RowKey, remote: RemoteId?, name: String = "photo.jpg") = AssetDetails(
  AssetRef(row, remote), null, AssetKind.Image, name, NOW, null, 100, 100, null, false, false, null, false, false, null, null, null, null, null, null, null, 0,
)

class FakeTimelines : TimelinePort {
  inner class Source(override val scope: TimelineScope) : TimelineSource {
    override val capabilities = setOf(TimelineCapability.Days)
    override val state = MutableStateFlow<TimelineState>(TimelineState.Loading)
    override val changes: Flow<RowChange> = emptyFlow()
    var isClosed = false

    /** Each row is the photo of the server's id of the same number. */
    override suspend fun details(rows: Collection<RowKey>): List<AssetDetails> = rows.map { details(it, RemoteId(0, it.low), names[it.low] ?: "photo.jpg") }
    override fun refresh() = Unit
    override fun close() {
      isClosed = true
    }
  }

  /** Of the photos by number. */
  val names = HashMap<Long, String>()
  val opened = ArrayList<Source>()
  override fun open(scope: TimelineScope) = Source(scope).also { opened += it }
  override suspend fun rowOf(asset: RemoteId): RowKey? = null
}
