package de.opennoodle.gallery.feature.places

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.GeoBounds
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.map.MapMarker
import de.opennoodle.gallery.ui.map.MarkerIndex
import de.opennoodle.gallery.ui.map.MarkerPictures
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class MarkerBoardTest {
  private val index = MarkerIndex(markers(GeoPoint(52.5, 13.4), GeoPoint(-18.0, 178.0)))
  private val clusters get() = index.clusters(GeoBounds.World, 5.0)
  private val asked = ArrayList<Long>()
  private var photo: suspend (Long) -> Bitmap? = { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF00FF00.toInt()) } }
  private val board = MarkerBoard(
    MarkerPictures(1f, Locale.ENGLISH, MarkerPictures.Colors(-1, 0xFF0000FF.toInt(), -1)),
    { of, _ ->
      synchronized(asked) { asked += of.ref.row.low }
      photo(of.ref.row.low)
    },
    { rows: List<RowKey> -> rows.map { details(it.low) } }, Dispatchers.Default,
  )

  private fun run(block: suspend () -> Unit) = runBlocking { withTimeout(10_000) { block() } }
  private fun MapMarker.middle() = picture.getPixel(picture.width / 2, picture.height / 2)

  @Test
  fun `markers are there at once, and their photos when they come`() = run {
    val wait = CompletableDeferred<Unit>()
    val coming = photo
    photo = { wait.await(); coming(it) }
    val first = board.markers(index, clusters).first()
    assertEquals(listOf(52.5, -18.0), first.map { it.at.latitude })
    assertTrue(first.none { it.middle() == 0xFF00FF00.toInt() })
    wait.complete(Unit)
    val last = board.markers(index, clusters).toList().last()
    assertTrue(last.all { it.middle() == 0xFF00FF00.toInt() })
    assertNotEquals("another picture has another name", first.map { it.id }, last.map { it.id })
  }

  @Test
  fun `what is drawn is not drawn again, and a photo that cannot be had is asked for again`() = run {
    photo = { if (it == 2L) null else Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888) }
    val before = board.markers(index, clusters).toList().last()
    val again = board.markers(index, clusters).toList().last()
    assertSame(before[0].picture, again[0].picture)
    assertEquals(listOf(1L, 2L, 2L), asked.sorted())
    board.clear()
    board.markers(index, clusters).toList()
    assertEquals(listOf(1L, 1L, 2L, 2L, 2L), asked.sorted())
  }

  @Test
  fun `the number is part of the picture`() = run {
    val one = board.markers(index, clusters).toList().last()[0]
    val two = MarkerIndex(markers(GeoPoint(52.5, 13.4), GeoPoint(52.5, 13.4)))
    val more = board.markers(two, two.clusters(GeoBounds.World, 5.0)).toList().last().single()
    assertNotEquals(one.id, more.id)
    assertEquals(one.id.substringBefore(' '), more.id.substringBefore(' '))
  }
}
