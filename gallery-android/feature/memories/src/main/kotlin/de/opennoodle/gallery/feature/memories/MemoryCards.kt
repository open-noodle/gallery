package de.opennoodle.gallery.feature.memories

import android.graphics.RectF
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import de.opennoodle.gallery.core.model.RemoteId

/** The cards a memory is opened from and goes back to. */
interface MemoryCards {
  /** In pixels. */
  val radius: Float

  /** The card that is open leaves its place empty. */
  var hidden: RemoteId?

  fun art(memory: RemoteId): MemoryArt?

  /** In the window, or null when it cannot be seen. */
  fun rectOf(memory: RemoteId): RectF?

  /** Scrolls it into view when it is not, without motion. */
  suspend fun reveal(memory: RemoteId)
}

/** Those of a row or a grid of composables. [scrollTo]: the list's own way to one that is not composed. */
@Stable
class PlacedCards(override val radius: Float, private val scrollTo: suspend (RemoteId) -> Unit) : MemoryCards {
  private val places = HashMap<RemoteId, LayoutCoordinates>()
  private val arts = HashMap<RemoteId, MemoryArt>()

  override var hidden by mutableStateOf<RemoteId?>(null)

  override fun art(memory: RemoteId) = arts[memory]

  override fun rectOf(memory: RemoteId): RectF? = places[memory]?.takeIf { it.isAttached }?.let { place ->
    val seen = place.boundsInWindow()
    // Half of it behind something is no place to fly to.
    if (seen.width < place.size.width * .5f || seen.height < place.size.height * .5f || seen.width < 8f || seen.height < 8f) return null
    // All of the card, though some of it may be cut off.
    val whole = place.boundsInWindow(clipBounds = false)
    RectF(whole.left, whole.top, whole.right, whole.bottom)
  }

  override suspend fun reveal(memory: RemoteId) {
    if (rectOf(memory) == null) scrollTo(memory)
  }

  internal fun placed(memory: RemoteId, art: MemoryArt, at: LayoutCoordinates) {
    arts[memory] = art
    places[memory] = at
  }

  internal fun left(memory: RemoteId, art: MemoryArt) {
    if (arts[memory] !== art) return
    arts.remove(memory)
    places.remove(memory)
  }
}
