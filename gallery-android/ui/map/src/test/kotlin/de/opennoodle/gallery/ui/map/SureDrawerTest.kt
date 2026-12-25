package de.opennoodle.gallery.ui.map

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.createBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** The library may answer with one more picture of the map before: another photo's place (#1532). */
@RunWith(AndroidJUnit4::class)
class SureDrawerTest {
  private class Library : MapDrawer {
    val asked = ArrayList<SmallMap>()
    var hasEnded = false
    private var done: ((ImageBitmap?) -> Unit)? = null

    override fun draw(map: SmallMap, done: (ImageBitmap?) -> Unit) {
      check(!hasEnded) { "it was taken down" }
      check(this.done == null) { "one at a time" }
      asked += map
      this.done = done
    }

    /** Each picture is a bitmap of its own, also where it looks the same. */
    fun gives(color: Int?) = done!!.also { done = null }(color?.let { c -> createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(c) }.asImageBitmap() })

    override fun end() {
      hasEnded = true
    }
  }

  private val library = Library()
  private val drawer = SureDrawer(library)
  private val told = ArrayList<Int?>()

  private fun at(place: Int, style: String = "light", width: Int = 300) = SmallMap(style, MapPosition(GeoPoint(place.toDouble(), 0.0), 12.0), width, 150, 2f)

  private fun draw(map: SmallMap) = drawer.draw(map) { told += it?.asAndroidBitmap()?.getPixel(0, 0) }

  private fun drawn(map: SmallMap, color: Int) {
    draw(map)
    library.gives(color)
    told.clear()
    library.asked.clear()
  }

  @Test
  fun `a picture is taken as it comes`() {
    draw(at(1))
    library.gives(Color.RED)
    draw(at(2))
    library.gives(Color.GREEN)
    assertEquals(listOf<Int?>(Color.RED, Color.GREEN), told)
    assertEquals(listOf(at(1), at(2)), library.asked)
  }

  @Test
  fun `one more of the map before is not taken for the next one`() {
    drawn(at(1), Color.RED)
    draw(at(2))
    library.gives(Color.RED)
    assertEquals("not told yet", emptyList<Int?>(), told)
    library.gives(Color.GREEN)
    assertEquals(listOf<Int?>(Color.GREEN), told)
    assertEquals(listOf(at(2), at(2)), library.asked)
  }

  /** There is only one that comes late. */
  @Test
  fun `two places may look the same, as on the open sea`() {
    drawn(at(1), Color.BLUE)
    draw(at(2))
    library.gives(Color.BLUE)
    library.gives(Color.BLUE)
    assertEquals(listOf<Int?>(Color.BLUE), told)
  }

  /** The credits in the picture are those of the new style, and the size may be the new one as well. */
  @Test
  fun `in another style or size the first is never taken`() {
    drawn(at(1), Color.RED)
    for (map in listOf(at(1, style = "dark"), at(1, style = "dark", width = 200))) {
      told.clear()
      draw(map)
      library.gives(Color.LTGRAY)
      assertEquals("$map", emptyList<Int?>(), told)
      library.gives(Color.YELLOW)
      assertEquals("$map", listOf<Int?>(Color.YELLOW), told)
    }
  }

  @Test
  fun `the same map again is the same picture`() {
    drawn(at(1), Color.RED)
    draw(at(1))
    library.gives(Color.RED)
    assertEquals(listOf<Int?>(Color.RED), told)
  }

  @Test
  fun `what fails is told, first or second`() {
    draw(at(1))
    library.gives(null)
    drawn(at(1), Color.RED)
    draw(at(2))
    library.gives(Color.RED)
    library.gives(null)
    assertEquals(listOf<Int?>(null), told)
  }

  @Test
  fun `ended, it asks for nothing more`() {
    drawn(at(1), Color.RED)
    draw(at(2))
    drawer.end()
    library.gives(Color.RED)
    assertEquals(listOf(at(2)), library.asked)
    assertEquals(emptyList<Int?>(), told)
  }
}
