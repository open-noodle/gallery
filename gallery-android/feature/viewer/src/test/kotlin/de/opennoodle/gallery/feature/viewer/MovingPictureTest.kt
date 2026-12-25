package de.opennoodle.gallery.feature.viewer

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.RectF
import android.graphics.drawable.AnimatedImageDrawable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.core.graphics.createBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.create.Gif
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import kotlin.math.abs

/** A GIF moves in the viewer, and only where it is looked at. */
@RunWith(AndroidJUnit4::class)
class MovingPictureTest {
  @get:Rule val compose = createComposeRule()
  private lateinit var scene: Scene

  private val red = 0xC02020
  private val green = 0x20A040

  /** Red, then green. Its left half is darker, so that what is cut off shows. */
  private fun gif(width: Int = 40, height: Int = 30) = Gif.file(
    listOf(red, green).map { color -> Gif.Image(width, height, IntArray(width * height) { if (it % width < width / 2) color / 2 and 0x7F7F7F else color }) }, listOf(0, 1), 10,
  )

  private fun moving(number: Long) = photo(number, animated = true)

  private fun show(vararg photos: AssetDetails, reduced: Boolean = false, files: Boolean = true) {
    compose.setContent {
      val scope = rememberCoroutineScope()
      Window {
        CompositionLocalProvider(LocalMotionPolicy provides if (reduced) MotionPolicy.Reduced else MotionPolicy.Full) {
          val made = remember { Scene(scope).also { scene = it } }
          ViewerOverlay(made.stage, { made.covers = it })
        }
      }
    }
    compose.runOnIdle {
      if (files) for (one in photos) if (one.isAnimated) scene.pictures.files[one.ref.row] = gif()
      scene.timelines.show(*photos)
      scene.stage.open(TimelineScope.Main(), photos.first().ref.row)
    }
    compose.waitForIdle()
  }

  @Test
  fun `the open one plays, and stands still when the next is looked at`() {
    show(moving(1), moving(2), photo(3))
    val first = scene.pictures.moving.single()
    assertEquals("not the one beside it", row(1), first.first)
    assertTrue(first.second.isRunning)
    compose.onNodeWithTag("viewer-pages").performTouchInput { swipeLeft() }
    compose.waitForIdle()
    assertFalse(first.second.isRunning)
    assertEquals(listOf(row(1), row(2)), scene.pictures.moving.map { it.first })
    assertTrue(scene.pictures.moving[1].second.isRunning)
    compose.onNodeWithTag("viewer-pages").performTouchInput { swipeRight() }
    compose.waitForIdle()
    assertTrue("it goes on", scene.pictures.moving.last { it.first == row(1) }.second.isRunning)
  }

  @Test
  fun `a photo that stands still has no file to play`() {
    show(photo(1))
    assertTrue(scene.pictures.moving.isEmpty())
  }

  @Test
  fun `it stands still for those who want less motion`() {
    show(moving(1), reduced = true)
    assertTrue(scene.pictures.moving.isEmpty())
  }

  @Test
  fun `one that could not be had is tried again when the network comes`() {
    show(moving(1), files = false)
    compose.runOnIdle { scene.online.value = false }
    compose.waitForIdle()
    assertTrue(scene.pictures.moving.isEmpty())
    compose.runOnIdle {
      scene.pictures.files[row(1)] = gif()
      scene.online.value = true
    }
    compose.waitForIdle()
    assertTrue(scene.pictures.moving.single().second.isRunning)
  }

  @Test
  fun `it covers its place like the still picture`() {
    val drawable = ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(gif(400, 300)))) as AnimatedImageDrawable
    val picture = MovingPicture()
    val page = createBitmap(300, 300)
    assertFalse("nothing to draw yet", picture.draw(Canvas(page), RectF(0f, 0f, 300f, 300f), 1f))
    picture.show(drawable)
    assertSame(drawable, picture.drawable)
    assertTrue(picture.draw(Canvas(page), RectF(100f, 100f, 200f, 200f), 1f))
    assertEquals("nothing beside it", 0, page.getPixel(90, 150))
    assertEquals(0, page.getPixel(210, 150))
    assertTrue("its middle is in the middle", isNear(page.getPixel(140, 150), 0x601010) && isNear(page.getPixel(160, 150), red))
  }

  private fun isNear(pixel: Int, color: Int) = listOf(Color.red(pixel) - Color.red(color), Color.green(pixel) - Color.green(color), Color.blue(pixel) - Color.blue(color)).all { abs(it) <= 12 }
}
