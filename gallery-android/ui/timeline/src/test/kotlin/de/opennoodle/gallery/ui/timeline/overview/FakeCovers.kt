package de.opennoodle.gallery.ui.timeline.overview

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import de.opennoodle.gallery.core.image.BitmapGraphics
import de.opennoodle.gallery.core.image.ImageError
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.core.image.Loaded
import de.opennoodle.gallery.core.image.PageGraphics
import de.opennoodle.gallery.core.image.Squares
import de.opennoodle.gallery.core.image.Tiles
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation

/** The pipeline without a GPU: bitmaps stay where the JVM can draw them. */
private object SoftwareGraphics : PageGraphics<Bitmap> by BitmapGraphics {
  override fun toScreen(picture: Bitmap) = picture
}

/** Each photo its own color with a bright corner, three by two. */
private fun photo(low: Long, side: Int): Bitmap {
  val bitmap = Bitmap.createBitmap(side * 3 / 2, side, Bitmap.Config.ARGB_8888)
  val canvas = Canvas(bitmap)
  canvas.drawColor(Color.HSVToColor(floatArrayOf((low * 47 % 360).toFloat(), .45f, .75f)))
  canvas.drawRect(side * .4f, side * .2f, side * .8f, side * .5f, Paint().apply { color = Color.HSVToColor(floatArrayOf((low * 91 % 360).toFloat(), .7f, .95f)) })
  return bitmap
}

internal enum class Serving { Photos, Nothing, Failing }

internal class FakeCovers(var serving: Serving = Serving.Photos, var now: () -> Long = { 0 }) {
  private val scope = CoroutineScope(Job())
  val requested = ArrayList<Pair<Long, Int>>()

  /** While set, pictures wait for it, as those of a slow server. */
  var held: CompletableDeferred<Unit>? = null

  /** Rows that were looked up. */
  var asked = 0
  val tiles = OverviewTiles { onReady ->
    Tiles(
      scope, SoftwareGraphics, { rows -> asked += rows.size; rows.map { ImageSubject.Photo(AssetRef(it, RemoteId(1, it.low)), 1) } },
      { photo, side, _ ->
        requested += photo.ref.row.low to side
        held?.await()
        when (serving) {
          Serving.Photos -> Loaded(photo(photo.ref.row.low, side), true)
          Serving.Nothing -> awaitCancellation()
          Serving.Failing -> throw ImageError.Unavailable(null)
        }
      },
      BitmapGraphics::hash, Squares(SoftwareGraphics), Dispatchers.Unconfined, { now() }, 1, reach = 1, onReady = onReady,
    )
  }
}

/** Plain English, as it is read aloud. */
internal object PlainOverviewWords : OverviewWords {
  private val names = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
  override fun year(year: Int) = "$year"
  override fun month(span: Span) = names[span.monthOfYear]
  override fun monthAndYear(span: Span) = "${names[span.monthOfYear]} ${span.year}"
  override fun day(epochDay: Int) = java.time.LocalDate.ofEpochDay(epochDay.toLong()).let { "${it.dayOfMonth} ${names[it.monthValue - 1]} ${it.year}" }
  override fun number(number: Int) = "$number"
  override fun photos(count: Int) = if (count == 1) "1 photo" else "$count photos"
  override val initials = names.map { it.take(1) }
  override fun card(period: String, count: Int, showsMonths: Boolean) = "$period, ${photos(count)}, ${if (showsMonths) "show months" else "show days"}"
  override fun entry(period: String, count: Int) = "$period, ${photos(count)}"
  override val scrubber = "Position in time"
}
