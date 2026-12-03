package de.opennoodle.gallery.ui.timeline

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import de.opennoodle.gallery.core.api.TileMarks
import de.opennoodle.gallery.core.image.BitmapGraphics
import de.opennoodle.gallery.core.image.ImageBudgets
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.core.image.Loaded
import de.opennoodle.gallery.core.image.PageCanvas
import de.opennoodle.gallery.core.image.PageGraphics
import de.opennoodle.gallery.core.image.Pages
import de.opennoodle.gallery.core.image.Squares
import de.opennoodle.gallery.core.image.Tiles
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job

/** The pipeline without a GPU: bitmaps stay where the JVM can draw them. */
internal object SoftwareGraphics : PageGraphics<Bitmap> by BitmapGraphics {
  override fun toScreen(picture: Bitmap) = picture
  override fun canvas(width: Int, height: Int) = canvas(width, height, 0)
  override fun canvas(width: Int, height: Int, background: Int): PageCanvas<Bitmap> {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(background) }
    val canvas = Canvas(bitmap)
    return object : PageCanvas<Bitmap> {
      override fun photo(left: Float, top: Float, side: Float, picture: Bitmap) =
        canvas.drawBitmap(picture, null, android.graphics.RectF(left, top, left + side, top + side), null)
      override fun fill(left: Float, top: Float, side: Float, argb: Int) = canvas.drawRect(left, top, left + side, top + side, Paint().apply { color = argb })
      override fun hash(left: Float, top: Float, side: Float, pixels: de.opennoodle.gallery.core.image.HashPixels) = Unit
      override fun snapshot(): Bitmap? = bitmap.copy(Bitmap.Config.ARGB_8888, false)
      override fun recycle() = bitmap.recycle()
    }
  }
}

/** Each photo is its own color with a bright corner, the same in every size. */
internal fun photo(low: Long, side: Int): Bitmap {
  val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
  val canvas = Canvas(bitmap)
  canvas.drawColor(Color.HSVToColor(floatArrayOf((low * 47 % 360).toFloat(), .45f, .75f)))
  canvas.drawRect(side * .1f, side * .6f, side * .4f, side * .9f, Paint().apply { color = Color.HSVToColor(floatArrayOf((low * 91 % 360).toFloat(), .7f, .95f)) })
  return bitmap
}

internal class FakePictures(var loads: Boolean = true, var now: () -> Long = { 0 }) {
  private val scope = CoroutineScope(Job())
  val requested = ArrayList<Long>()

  /** Photos that come. The others never do. */
  var arrives: (Long) -> Boolean = { true }
  private val photos: suspend (List<RowKey>) -> List<ImageSubject.Photo> = { rows -> rows.map { ImageSubject.Photo(AssetRef(it, RemoteId(1, it.low)), 1) } }
  private val load: suspend (ImageSubject.Photo, Int) -> Loaded<Bitmap> = { photo, side ->
    requested += photo.ref.row.low
    if (!loads || !arrives(photo.ref.row.low)) kotlinx.coroutines.awaitCancellation()
    Loaded(photo(photo.ref.row.low, side), true)
  }
  private val squares = Squares(SoftwareGraphics)
  val pictures = GridPictures(
    { Pages(scope, SoftwareGraphics, photos, { photo, side, _ -> load(photo, side) }, squares, Dispatchers.Unconfined, { now() }, 1, reach = 1, onReady = it) },
    { Tiles(scope, SoftwareGraphics, photos, { photo, side, _ -> load(photo, side) }, { photo(0, 8) }, squares, Dispatchers.Unconfined, { now() }, 1, reach = 1, onReady = it) },
    ImageBudgets.of(8L shl 30, false),
  )
}

/** Plain English, as it is read aloud. */
internal object PlainGridWords : GridWords, DateWords by PlainWords {
  override val select = "Select"
  override val deselect = "Deselect"
  override val open = "Open"
  override val zoomIn = "Larger photos"
  override val zoomOut = "Smaller photos"
  override val scrubber = "Position in time"
  override val video = "Video"
  override val image = "Image"
  override val motion = "Motion photo"
  override val animated = "Animated image"
  override val favorite = "Favorite"
  override val notBackedUp = "Not backed up yet"
  override val uploading = "Uploading"
  override val waiting = "Waiting"
  override val uploadFailed = "Upload failed"
  override fun stack(count: String?) = if (count == null) "Stack" else "Stack of $count"
  override fun spaces(count: Int) = if (count == 1) "In a space" else "In $count spaces"
  override fun selectPeriod(period: String) = "Select $period"
  override fun photos(count: Int) = "$count photos"
}

internal fun marks(low: Long, duration: Long? = null, animated: Boolean = false, stack: Int = 0, spaces: Int = 0, color: String? = null) =
  TileMarks(RowKey(0, low), duration, animated, stack, spaces, color)
