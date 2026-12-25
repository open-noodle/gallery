package de.opennoodle.gallery.ui.editing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import de.opennoodle.gallery.core.rest.editor.StickerCalls
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt

/** The uploaded stickers that marks show, by their ids. What draws them is drawn again once one is there. */
object StickerPictures {
  private val all = mutableStateMapOf<String, Bitmap>()

  operator fun get(id: String): Bitmap? = all[id]

  /** False when it is no picture. */
  fun add(file: ByteArray, id: String): Boolean {
    all[id] = decoded(file, OwnStickers.MOST_EDGE) ?: return false
    return true
  }

  /** Keeps those of a photo, and says which of them can be drawn. */
  fun add(files: Map<String, ByteArray>): Set<String> = files.filter { (id, file) -> all[id] != null || add(file, id) }.keys

  /** A width and a height; a square until it is there. */
  internal fun size(id: String): Pair<Double, Double> = all[id]?.let { it.width.toDouble() to it.height.toDouble() } ?: (1.0 to 1.0)

  /** Around the middle of [on], its longer side as long as [size]. */
  internal fun draw(id: String, size: Double, alpha: Int, on: Canvas) {
    val picture = all[id] ?: return
    val part = size / max(picture.width, picture.height)
    val x = (picture.width * part / 2).toFloat()
    val y = (picture.height * part / 2).toFloat()
    on.drawBitmap(picture, null, RectF(-x, -y, x, y), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { this.alpha = alpha })
  }

  /** In the colours a browser draws in, turned as the file says; null when it is no picture. */
  internal fun decoded(file: ByteArray, longest: Int): Bitmap? = try {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(file))) { decoder, info, _ ->
      val part = longest.toDouble() / max(info.size.width, info.size.height)
      if (part < 1) decoder.setTargetSize((info.size.width * part).roundToInt().coerceAtLeast(1), (info.size.height * part).roundToInt().coerceAtLeast(1))
      decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
      decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
    }
  } catch (_: IOException) {
    null
  }
}

/** The stickers someone uploaded, the newest first. They are on the server, so every device has them. */
@Stable
class OwnStickers(private val calls: StickerCalls) {
  class NoPicture : Exception()

  private val held = mutableStateListOf<String>()
  val ids: List<String> get() = held

  /** The server knows them; until it has answered nothing is offered. */
  var isKnown by mutableStateOf(false)
    private set

  private val pictures = mutableStateMapOf<String, ImageBitmap>()

  /** To choose them by. */
  val small: Map<String, ImageBitmap> get() = pictures

  suspend fun load() {
    val all = attempt { calls.list() } ?: return
    held.clear()
    held.addAll(all)
    isKnown = true
  }

  suspend fun loadSmall(id: String, on: CoroutineDispatcher) {
    if (pictures[id] != null) return
    val file = attempt { calls.picture(id) } ?: return
    withContext(on) { StickerPictures.decoded(file, SMALL_EDGE) }?.let { pictures[id] = it.asImageBitmap() }
  }

  /** Fetches it, so that it can be drawn. */
  suspend fun prepare(id: String, on: CoroutineDispatcher) {
    if (StickerPictures[id] != null) return
    val file = calls.picture(id)
    if (!withContext(on) { StickerPictures.add(file, id) }) throw NoPicture()
  }

  /** Any picture a phone has, made small enough. */
  suspend fun upload(file: ByteArray, on: CoroutineDispatcher): String {
    val png = withContext(on) { png(file) } ?: throw NoPicture()
    val id = calls.add(png)
    withContext(on) { StickerPictures.add(png, id) }
    held.remove(id)
    held.add(0, id)
    return id
  }

  /** Photos it is on keep it. */
  suspend fun remove(id: String) {
    calls.remove(id)
    held.remove(id)
  }

  private suspend fun <T> attempt(ask: suspend () -> T): T? = try {
    ask()
  } catch (e: CancellationException) {
    throw e
  } catch (_: Exception) {
    null
  }

  companion object {
    /** The server takes no larger one, in pixels and as base64. */
    internal const val MOST_EDGE = 512
    internal const val MOST_LETTERS = 1_200_000
    private const val SMALL_EDGE = 160

    internal fun png(file: ByteArray, mostLetters: Int = MOST_LETTERS): ByteArray? {
      var edge = MOST_EDGE.toDouble()
      while (edge >= 1) {
        val picture = StickerPictures.decoded(file, edge.toInt()) ?: return null
        val out = ByteArrayOutputStream()
        if (!picture.compress(Bitmap.CompressFormat.PNG, 100, out)) return null
        if ((out.size() + 2) / 3 * 4 <= mostLetters) return out.toByteArray()
        edge *= .8
      }
      return null
    }
  }
}

/** Fetches the uploaded stickers on the page that are not here, as after the process ended; once more when [again] changes. */
@Composable
fun FetchStickers(desk: MarkupDesk, again: Any? = Unit) {
  val own = desk.own ?: return
  val drawing = LocalDrawing.current
  for (id in desk.missing) {
    key(id) {
      LaunchedEffect(own, again) {
        try {
          own.prepare(id, drawing)
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          // It is not drawn, and nothing is saved without it.
        }
      }
    }
  }
}
