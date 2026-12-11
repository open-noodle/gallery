package de.opennoodle.gallery.feature.places

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.image.ImageError
import de.opennoodle.gallery.core.image.ImageLoader
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.image.ImageRequest
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.map.MapCluster
import de.opennoodle.gallery.ui.map.MapMarker
import de.opennoodle.gallery.ui.map.MarkerIndex
import de.opennoodle.gallery.ui.map.MarkerPictures
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

/** Squares of photos. Null where none can be had now. */
@Stable
fun interface PlacePictures {
  suspend fun photo(of: AssetDetails, side: Int): Bitmap?

  companion object {
    fun of(loader: ImageLoader<Bitmap>) = PlacePictures { photo, side ->
      try {
        loader.load(ImageRequest(ImageSubject.Photo.of(photo), ImagePurpose.Cell, side)).picture
      } catch (_: ImageError) {
        null
      }
    }
  }
}

@Composable
internal fun Photo(of: AssetDetails?, color: Int, pictures: PlacePictures, modifier: Modifier = Modifier) {
  var side by remember { mutableStateOf(0) }
  val picture by produceState<ImageBitmap?>(null, of?.ref, of?.contentVersion, side > 0, pictures) {
    value = if (of == null || side == 0) null else pictures.photo(of, side)?.asImageBitmap()
  }
  Box(modifier.background(Color(color)).onSizeChanged { side = it.width }) {
    picture?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
  }
}

/**
 * Pictures for clusters: at once with what is there, and again as photos come. What was drawn is drawn once, as long as it is on the
 * map.
 */
class MarkerBoard(
  private val drawn: MarkerPictures,
  private val pictures: PlacePictures,
  private val details: suspend (List<RowKey>) -> List<AssetDetails>,
  private val worker: CoroutineDispatcher = Dispatchers.Default,
) {
  private class Made(val marker: MapMarker, val hasPhoto: Boolean)

  private var made = HashMap<String, Made>()

  fun markers(index: MarkerIndex, clusters: List<MapCluster>): Flow<List<MapMarker>> = channelFlow {
    val keyed = clusters.map { cluster ->
      val row = index.markers.row(cluster.newest)
      Triple(cluster, row, "${row.low} ${cluster.count}")
    }
    val now = HashMap<String, Made>()
    val news = Channel<Unit>(Channel.CONFLATED)
    for ((cluster, _, key) in keyed) {
      val known = made[key]
      now[key] = if (known != null) Made(MapMarker(known.marker.id, cluster.at, known.marker.picture), known.hasPhoto) else Made(MapMarker("$key -", cluster.at, drawn.draw(null, 0, cluster.count)), false)
    }
    made = now
    fun shown() = synchronized(now) { keyed.map { now.getValue(it.third).marker } }
    send(shown())
    val missing = keyed.filter { !now.getValue(it.third).hasPhoto }
    if (missing.isEmpty()) return@channelFlow
    val known = details(missing.map { it.second }).associateBy { it.ref.row }
    val work = launch {
      for ((cluster, row, key) in missing) launch {
        val photo = known[row]?.let { pictures.photo(it, drawn.photoSide) } ?: return@launch
        val picture = drawn.draw(photo, 0, cluster.count)
        synchronized(now) { now[key] = Made(MapMarker("$key +", cluster.at, picture), true) }
        news.trySend(Unit)
      }
    }
    launch {
      work.join()
      news.close()
    }
    for (one in news) send(shown())
  }.conflate().flowOn(worker)

  /** What was drawn goes: the app is not on the screen. */
  fun clear() {
    made = HashMap()
  }
}
