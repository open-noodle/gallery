package de.opennoodle.gallery.feature.widget

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineOrder
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

/** Photos that may be shown, as far as this phone knows: never a locked one, or one in the trash. */
interface WidgetPhotos {
  /** Some still photos of [choice], at most [count], in no order. Only those the server has: a widget opens them by their id. */
  suspend fun random(choice: PhotoChoice, count: Int): List<AssetDetails>

  /** Those of [assets] that are here. */
  suspend fun among(assets: Collection<RemoteId>): List<AssetDetails>

  /**
   * Still photos of an album or a Space, at most [count], newest added first: of its most recently taken [NEWEST_AMONG], as many as one
   * look reads, so a photo taken long ago and added today may be missed. Only those the server has.
   */
  suspend fun newest(choice: PhotoChoice, count: Int): List<AssetDetails>

  companion object {
    const val NEWEST_AMONG = 200
  }
}

/** From what was synced, so that a widget changes without the server too. */
internal class TimelinePhotos(private val timelines: TimelinePort, private val random: Random = Random) : WidgetPhotos {
  override suspend fun random(choice: PhotoChoice, count: Int): List<AssetDetails> = choice.scope?.let { scope ->
    read(scope) { source, index -> details(source, sample(index, count)).filter { it.kind == AssetKind.Image } }
  }.orEmpty()

  override suspend fun newest(choice: PhotoChoice, count: Int): List<AssetDetails> = choice.scope?.let { scope ->
    read(scope) { source, index ->
      val newestFirst = index.order == TimelineOrder.NewestFirst
      val positions = (0 until index.size).let { if (newestFirst) it else it.reversed() }.asSequence()
        .filter { index.flags[it] and (TileFlags.ON_SERVER or TileFlags.VIDEO) == TileFlags.ON_SERVER }.take(WidgetPhotos.NEWEST_AMONG).toList()
      details(source, positions.map(index::key)).filter { it.kind == AssetKind.Image }
        .sortedWith(compareByDescending<AssetDetails> { it.uploadedAt ?: it.createdAt }.thenBy { "${it.ref.remote}" }).take(count)
    }
  }.orEmpty()

  override suspend fun among(assets: Collection<RemoteId>): List<AssetDetails> {
    if (assets.isEmpty()) return emptyList()
    return read(TimelineScope.RemoteAssets(assets.toList())) { source, index -> details(source, List(index.size, index::key)) }
  }

  private suspend fun details(source: TimelineSource, rows: List<RowKey>) = source.details(rows).filter(::mayShow)

  private suspend fun <T> read(scope: TimelineScope, use: suspend (TimelineSource, IndexSnapshot) -> List<T>): List<T> {
    val source = timelines.open(scope) ?: return emptyList()
    return source.use {
      // No index comes when the account went meanwhile.
      when (val state = withTimeout(LONGEST) { source.state.first { it != TimelineState.Loading } }) {
        is TimelineState.Ready -> use(source, state.snapshot)
        is TimelineState.Failed -> throw state.cause
        TimelineState.Loading -> emptyList()
      }
    }
  }

  /** Every photo is as likely as any other. One pass, and no list of them all. */
  internal fun sample(index: IndexSnapshot, count: Int): List<RowKey> {
    val taken = ArrayList<Int>(count)
    var seen = 0
    for (position in 0 until index.size) {
      if (index.flags[position] and (TileFlags.ON_SERVER or TileFlags.VIDEO) != TileFlags.ON_SERVER) continue
      if (taken.size < count) taken += position
      else random.nextInt(seen + 1).let { if (it < count) taken[it] = position }
      seen++
    }
    return taken.shuffled(random).map(index::key)
  }

  /** Null: none this version knows. */
  private val PhotoChoice.scope: TimelineScope?
    get() = when (this) {
      PhotoChoice.All -> TimelineScope.Main()
      PhotoChoice.Favorites -> TimelineScope.Favorites
      is PhotoChoice.Album -> TimelineScope.Album(id)
      is PhotoChoice.Space -> TimelineScope.Space(id)
      is PhotoChoice.Person -> TimelineScope.Person(id)
      // Only the server knows them: the writer asks it.
      is PhotoChoice.SpacePerson, is PhotoChoice.Birthdays, is PhotoChoice.Unknown -> null
      // A pulse's: no photos of their own.
      PhotoChoice.Spaces -> null
    }

  private companion object {
    val LONGEST = 30.seconds
  }
}

/** Once more, wherever it comes from: what is on a home screen is seen by whoever sees the phone. */
internal fun mayShow(photo: AssetDetails): Boolean =
  photo.ref.remote != null && photo.deletedAt == null && (photo.visibility == AssetVisibility.Timeline || photo.visibility == AssetVisibility.Archive)
