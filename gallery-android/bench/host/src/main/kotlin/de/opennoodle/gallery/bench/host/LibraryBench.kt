package de.opennoodle.gallery.bench.host

import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.AlbumOrder
import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.Partners
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.image.Images
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.feature.library.LibraryFacts
import de.opennoodle.gallery.feature.library.LibraryModel
import de.opennoodle.gallery.feature.library.LibraryPictures
import de.opennoodle.gallery.feature.library.LibrarySlots
import de.opennoodle.gallery.feature.library.Pins
import de.opennoodle.gallery.feature.library.albumsShelf
import de.opennoodle.gallery.feature.library.deviceRow
import de.opennoodle.gallery.feature.library.listRows
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf

/**
 * Library over the made-up index of 200,000: its lists are parts of it, worked out when they are opened as the database would, and
 * its covers come through the app's own pipeline.
 */
class LibraryBench(private val core: FakeCore, images: Images, private val scope: CoroutineScope) {
  // Worked out once and off the main thread, as the database's indexes have them: what is measured is the page, not this stand-in.
  private val parts = java.util.concurrent.ConcurrentHashMap<TimelineScope, kotlinx.coroutines.Deferred<IndexSnapshot>>()

  private val timelines = object : TimelinePort {
    override fun open(scope: TimelineScope): TimelineSource = Listed(scope, parts.getOrPut(scope) {
      this@LibraryBench.scope.async(kotlinx.coroutines.Dispatchers.Default) { part(scope) }
    })
    override suspend fun rowOf(asset: RemoteId): RowKey? = null
  }

  private val settings = object : AppSettingsPort {
    override val state = MutableStateFlow(
      AppSettings(libraryPins = Pins.write(listOf(Route.Photos(PhotoList.Favorites), Route.Photos(PhotoList.Videos), Route.DeviceAlbum("v", "cam"), Route.Photos(PhotoList.Trash)))),
    )
    override fun change(edit: (AppSettings) -> AppSettings) {
      state.value = edit(state.value)
    }
  }

  private val albums = listOf("Camera", "Screenshots", "WhatsApp", "Downloads").mapIndexed { i, name ->
    DeviceAlbum(DeviceAlbumId("v", if (i == 0) "cam" else name), name, i == 0, 2_000 / (i + 1), null, null, AlbumSelection.None, true)
  }

  val model = LibraryModel(
    scope, timelines, settings, flowOf(LibraryFacts(Capabilities(setOf(Capability.SharedSpaces, Capability.Trash), loaded = true), true, 30)), flowOf(albums),
    flowOf(Partners.None),
  )
  val pictures = LibraryPictures.of(images.loader)
  /** Albums lead, as on a phone with Spaces in the dock, with covers from the made-up index. */
  private val shelfAlbums = flowOf(
    (1..12).map { i ->
      Album(
        RemoteId(7, i.toLong()), "Album $i", "", 0, 0, core.details(listOf(RowKey(0, i * 977L))).single(), false, AlbumOrder.NewestFirst, i * 37, null, null, null, null, false,
      )
    },
  )

  val slots = LibrarySlots(albums = albumsShelf(shelfAlbums, pictures), rows = listOf(listRows(model, PhotoList.RecentlyTaken, PhotoList.Archive), listRows(model, PhotoList.Trash), deviceRow(model)))

  /** As the lists would be: a filter over all of them, on each opening. */
  private fun part(scope: TimelineScope): IndexSnapshot {
    val all = core.first
    val keep: (Int) -> Boolean = when (scope) {
      TimelineScope.Favorites -> { i -> all.flags[i] and TileFlags.FAVORITE != 0 }
      TimelineScope.Videos -> { i -> all.flags[i] and TileFlags.VIDEO != 0 }
      TimelineScope.Archive -> { i -> i % 97 == 0 }
      TimelineScope.Trash -> { i -> i % 401 == 0 }
      is TimelineScope.DeviceAlbum -> { i -> i % 13 == 0 }
      else -> { _ -> true }
    }
    val positions = (0 until all.size).filter(keep)
    val days = IntArray(positions.size) { all.days[positions[it]] }
    val starts = positions.indices.filter { it == 0 || days[it] != days[it - 1] }.toIntArray()
    return IndexSnapshot(1, positions.size, null, LongArray(positions.size) { all.keyLow(positions[it]) }, days, IntArray(positions.size) { all.colors[positions[it]] },
      IntArray(positions.size) { all.flags[positions[it]] }, starts)
  }

  private inner class Listed(override val scope: TimelineScope, snapshot: kotlinx.coroutines.Deferred<IndexSnapshot>) : TimelineSource {
    override val capabilities = setOf(TimelineCapability.Days)
    override val state = MutableStateFlow<TimelineState>(TimelineState.Loading).also { state ->
      this@LibraryBench.scope.launch { state.value = TimelineState.Ready(snapshot.await()) }
    }
    override val changes: Flow<RowChange> = emptyFlow()
    override suspend fun details(rows: Collection<RowKey>): List<AssetDetails> = core.details(rows.toList())
    override fun refresh() = Unit
  }
}
