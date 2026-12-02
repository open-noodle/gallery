package de.opennoodle.gallery.bench.host

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.view.View
import androidx.activity.BackEventCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.timeline.PhotoPlaces
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OpenPhotoTest {
  private val places = object : PhotoPlaces {
    override val corner = 0f
    override var hidden: RowKey? = null
    override fun rectOf(row: RowKey) = RectF(40f, 60f, 80f, 100f)
    override fun reveal(row: RowKey) = true
  }
  private var asked = false
  private var time = 1000L
  private val view = OpenPhoto(ApplicationProvider.getApplicationContext(), places) { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) } }.apply {
    nextFrame = { asked = true }
    clock = { time }
    layout(0, 0, 200, 300)
  }

  /** What is on the screen: the view is drawn only when it asks for it, as a window does. */
  private var screen = Bitmap.createBitmap(200, 300, Bitmap.Config.ARGB_8888)

  /** Draws until it asks for no more; [each] sees every frame. */
  private fun settle(each: (Int) -> Unit = {}): Int {
    var frames = 0
    while (asked && frames < 400) {
      asked = false
      time += 16
      screen = Bitmap.createBitmap(200, 300, Bitmap.Config.ARGB_8888)
      (view as View).draw(Canvas(screen))
      each(frames++)
    }
    assertTrue("it never ends", frames < 400)
    return frames
  }

  private fun drawn(): Int = (0 until 200).sumOf { x -> (0 until 300).count { y -> screen.getPixel(x, y) != 0 } }

  private fun close(progress: Float = 0f) {
    if (progress > 0f) view.back.handleOnBackProgressed(BackEventCompat(0f, 0f, progress, BackEventCompat.EDGE_LEFT))
    view.back.handleOnBackPressed()
  }

  @Test fun `nothing of a photo stays after it was closed, again and again`() {
    repeat(3) { round ->
      view.open(RowKey(0, round + 1L))
      settle()
      assertTrue(drawn() > 0)
      close(progress = round * .4f)
      var wasHidden = true
      settle {
        // Its cell comes back while it still lies over it, so that the cell is never empty.
        if (places.hidden == null && wasHidden) {
          wasHidden = false
          assertTrue("the cell was empty", drawn() > 0)
        }
      }
      assertEquals("round $round", 0, drawn())
      assertNull(places.hidden)
    }
  }

  @Test fun `closed at any point of its flight, or opened again, it lands`() {
    for (at in listOf(0, 1, 2, 5, 9, 14, 30)) {
      view.open(RowKey(0, 1))
      var left = at
      while (left-- > 0 && asked) {
        asked = false
        time += 16
        (view as View).draw(Canvas(screen))
      }
      close(.5f)
      if (at % 2 == 0) {
        settle { if (it == 3) view.open(RowKey(0, 2)) }
        assertEquals(RowKey(0, 2), places.hidden)
        close()
      }
      settle()
      assertEquals("closed after $at frames", 0, drawn())
      assertNull(places.hidden)
    }
  }

  @Test fun `let go of, back leaves it open`() {
    view.open(RowKey(0, 1))
    settle()
    view.back.handleOnBackProgressed(BackEventCompat(0f, 0f, .7f, BackEventCompat.EDGE_LEFT))
    view.back.handleOnBackCancelled()
    settle()
    assertTrue(drawn() > 0)
    assertEquals(RowKey(0, 1), places.hidden)
  }
}
