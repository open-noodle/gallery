package de.opennoodle.gallery.feature.create

import android.graphics.Bitmap
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshotFlow
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.editor.Adjust
import de.opennoodle.gallery.core.rest.editor.AdjustPixels
import de.opennoodle.gallery.core.rest.editor.Look
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.conflate
import kotlinx.serialization.Serializable
import kotlin.math.min

/** A one-tap look of the photo editor on a photo of the page, and how strong it is. Without a [look] the photo is as it is. */
@Serializable
data class CollageLook(val look: Look? = null, val strength: Double = 100.0) {
  private val adjust: Adjust get() = look?.adjust(strength) ?: Adjust.Neutral

  /** All of it but the vignette, which lies around the frame and not around the photo. */
  val colours: Adjust get() = adjust.copy(vignette = 0.0)
  val vignette: Double get() = adjust.vignette
}

/** The look of all photos, and of those that have their own; that can be none. */
@Serializable
data class CollageLooks(private val all: CollageLook = CollageLook(), private val own: Map<RemoteId, CollageLook> = emptyMap()) {
  /** Of [id], or of all of them. */
  fun of(id: RemoteId?): CollageLook = own[id] ?: all

  /** For the photo with [id], or for all of them. */
  fun with(look: CollageLook, id: RemoteId?): CollageLooks = if (id == null) CollageLooks(look) else copy(own = own + (id to look))
}

/** One that lies in the graphics memory has no pixels to read, and cannot be drawn into a file. */
internal fun Bitmap.software(): Bitmap = if (config == Bitmap.Config.HARDWARE) copy(Bitmap.Config.ARGB_8888, false) else this

/** A copy in other colours, a strip at a time: a photo for the saved page is large. */
internal suspend fun Bitmap.coloured(colours: Adjust): Bitmap {
  val made = copy(Bitmap.Config.ARGB_8888, true)
  val work = AdjustPixels(colours)
  val pixels = IntArray(width * min(STRIP, height))
  for (top in 0 until height step STRIP) {
    currentCoroutineContext().ensureActive()
    val rows = min(STRIP, height - top)
    made.getPixels(pixels, 0, width, 0, top, width, rows)
    work.apply(pixels, until = width * rows)
    made.setPixels(pixels, 0, width, 0, top, width, rows)
  }
  return made
}

private const val STRIP = 128

/** The photos of the page on screen in their looks: worked out off the main thread, and again only for a photo that changed. */
@Stable
internal class LookedPhotos {
  private class Made(val source: Bitmap, val look: CollageLook, val picture: Bitmap)
  private data class Wanted(val id: RemoteId, val source: Bitmap, val look: CollageLook)

  private val made = mutableStateMapOf<RemoteId, Made>()

  /** How often one was worked out, for tests. */
  var count = 0
    private set

  /** Until a new look is there, the last one. */
  fun of(id: RemoteId, source: Bitmap?, look: CollageLook): Bitmap? =
    if (source == null || look.look == null) source else made[id]?.takeIf { it.source === source }?.picture ?: source

  suspend fun follow(model: CollageModel, on: CoroutineDispatcher) {
    snapshotFlow {
      model.maker.chosen.mapNotNull { id -> model.pictures[id]?.let { Wanted(id, it, model.looks.of(id)) } }.filter { it.look.look != null }
      // While a finger moves the strength, what comes in between is left out.
    }.conflate().collect { wanted ->
      made.keys.retainAll(wanted.mapTo(HashSet()) { it.id })
      val changed = wanted.filter { one -> made[one.id].let { it == null || it.source !== one.source || it.look != one.look } }
      count += changed.size
      made.putAll(coroutineScope { changed.map { async(on) { it.id to Made(it.source, it.look, it.source.coloured(it.look.colours)) } }.awaitAll() })
    }
  }
}
