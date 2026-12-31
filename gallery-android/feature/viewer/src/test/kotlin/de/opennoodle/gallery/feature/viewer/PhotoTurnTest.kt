package de.opennoodle.gallery.feature.viewer

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A photo over the window being made again (the phone turns, the theme changes): the next window has its picture from the start. */
@RunWith(AndroidJUnit4::class)
class PhotoTurnTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val restoration by lazy { StateRestorationTester(compose) }
  private val keeper = KeptPicture()
  private var madeAgain = false

  /** While set, the next window's pictures wait for it. */
  private var slow: CompletableDeferred<Unit>? = null

  /** The setting to load originals, for the windows made from then on. */
  private var originals = false

  /** The shorter side of the screen, for the windows made from then on. */
  private var side = 1080
  private lateinit var scene: Scene

  private fun show(vararg photos: AssetDetails) {
    restoration.setContent {
      val scope = rememberCoroutineScope()
      Window {
        val made = remember {
          Scene(scope, isMadeAgain = { madeAgain }, keptPicture = keeper, side = side).also {
            scene = it
            it.pictures.held = slow
            it.settings.value = it.settings.value.copy(loadOriginal = originals)
          }
        }
        ViewerOverlay(made.stage, { made.covers = it })
      }
    }
    compose.runOnIdle {
      scene.timelines.show(*photos)
      scene.stage.open(TimelineScope.Main(), photos.first().ref.row)
    }
    compose.waitForIdle()
  }

  /** The phone turns: the window goes to be made again, and the next one opens on [at] without its list, which [read] brings. */
  private fun turn(at: RowKey? = null) {
    val saved = compose.runOnIdle {
      madeAgain = true
      slow = CompletableDeferred()
      scene.stage.opened!!.let { if (at == null) it else it.copy(row = at) }.save()
    }
    restoration.emulateSavedInstanceStateRestore()
    compose.runOnIdle {
      madeAgain = false
      scene.stage.restore(OpenPhoto.restore(saved))
    }
    compose.waitForIdle()
  }

  private fun read(vararg photos: AssetDetails) {
    compose.runOnIdle { scene.timelines.show(*photos) }
    compose.waitForIdle()
  }

  /** The last picture the window had made for the photo it shows. */
  private fun shown(purpose: ImagePurpose = ImagePurpose.Preview): Bitmap =
    scene.pictures.made[scene.pictures.asked.indexOfLast { it == scene.stage.opened!!.row to purpose }]

  private fun load() {
    compose.runOnIdle { slow!!.complete(Unit) }
    compose.waitForIdle()
  }

  private fun standIns(count: Int) = compose.onAllNodesWithTag("viewer-turned").assertCountEquals(count)

  @Test
  fun `the next window shows its picture before it has read the list, and goes on with it`() {
    show(photo(1))
    val picture = shown()
    turn()
    standIns(1)
    assertFalse("it is not let go of", picture.isRecycled)
    read(photo(1))
    standIns(0)
    compose.onNodeWithTag("viewer-pages").assertExists()
    assertTrue("open, without a flight", scene.covers)
    assertFalse(picture.isRecycled)
    assertEquals("it has all there is", emptyList<Any>(), scene.pictures.asked)
  }

  @Test
  fun `with its details open, the picture is where its page is before the list is read`() {
    show(photo(1))
    /** How far down the picture begins: it is bright, and the ground above it dark. */
    fun top(): Int = compose.runOnUiThread {
      val view = compose.activity.window.decorView
      val shot = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(android.graphics.Canvas(it)) }
      (0 until shot.height).first { android.graphics.Color.red(shot.getPixel(shot.width / 2, it)) > 120 }
    }
    val whole = top()
    compose.onNodeWithTag("viewer-menu").performClick()
    compose.onNodeWithTag("menu:OpenInfo").performClick()
    compose.waitForIdle()
    val up = top()
    assertTrue("$up of $whole", up < whole / 2)
    turn()
    standIns(1)
    assertEquals(up, top())
    read(photo(1))
    assertEquals(up, top())
    compose.onNodeWithTag("viewer-details").assertExists()
  }

  @Test
  fun `they come back for whichever photo was opened, and for that one only`() {
    fun open() {
      compose.runOnIdle { scene.stage.close() }
      compose.waitForIdle()
      compose.runOnIdle { scene.stage.open(TimelineScope.Main(), row(1)) }
      compose.waitForIdle()
    }
    show(photo(1))
    // Each window counts its openings anew: this is the third of the first one.
    repeat(2) { open() }
    compose.onNodeWithTag("viewer-menu").performClick()
    compose.onNodeWithTag("menu:OpenInfo").performClick()
    compose.waitForIdle()
    repeat(2) {
      turn()
      read(photo(1))
      compose.onNodeWithTag("viewer-details").assertExists()
    }
    repeat(3) {
      open()
      compose.onNodeWithTag("viewer-details").assertDoesNotExist()
    }
  }

  @Test
  fun `an original is neither loaded again nor given up for a preview`() {
    originals = true
    show(photo(1))
    val picture = shown(ImagePurpose.Original)
    repeat(2) {
      turn()
      read(photo(1))
      load()
      assertEquals("turn $it", emptyList<Any>(), scene.pictures.asked)
      assertFalse(picture.isRecycled)
    }
  }

  @Test
  fun `in a larger window it is loaded for that size, and stays until then`() {
    show(photo(1))
    val small = shown()
    side = 1440
    turn()
    read(photo(1))
    assertFalse("it stands in", small.isRecycled)
    load()
    assertEquals(listOf(row(1) to ImagePurpose.Preview), scene.pictures.asked)
    assertTrue(small.isRecycled)
    val large = shown()
    turn()
    read(photo(1))
    load()
    assertEquals("of that size now", emptyList<Any>(), scene.pictures.asked)
    assertFalse(large.isRecycled)
  }

  @Test
  fun `an original is loaded for a larger window too, with no preview in between`() {
    originals = true
    show(photo(1))
    side = 1440
    turn()
    read(photo(1))
    load()
    assertEquals(listOf(row(1) to ImagePurpose.Original), scene.pictures.asked)
  }

  @Test
  fun `a smaller window and back load nothing`() {
    show(photo(1))
    val picture = shown()
    for (next in listOf(720, 1080)) {
      side = next
      turn()
      read(photo(1))
      load()
      assertEquals("$next", emptyList<Any>(), scene.pictures.asked)
      assertFalse(picture.isRecycled)
    }
  }

  @Test
  fun `turned again before the list is read, it is still there`() {
    show(photo(1))
    val picture = shown()
    repeat(3) {
      turn()
      standIns(1)
      assertFalse("turn $it", picture.isRecycled)
    }
    read(photo(1))
    standIns(0)
    assertFalse(picture.isRecycled)
    assertEquals("it has all there is", emptyList<Any>(), scene.pictures.asked)
  }

  @Test
  fun `closed before the list is read, it is let go of`() {
    show(photo(1))
    val picture = shown()
    repeat(2) { turn() }
    compose.runOnIdle { scene.stage.close() }
    compose.waitForIdle()
    assertTrue(picture.isRecycled)
    assertNull(keeper.take(row(1)))
  }

  @Test
  fun `turned before all of it came, the rest is loaded`() {
    show(photo(1))
    originals = true
    val picture = shown()
    turn()
    read(photo(1))
    assertFalse(picture.isRecycled)
    load()
    assertEquals(listOf(row(1) to ImagePurpose.Original), scene.pictures.asked)
    assertTrue("the given one is let go of", picture.isRecycled)
    assertFalse(shown(ImagePurpose.Original).isRecycled)
  }

  @Test
  fun `another size that stood in is not taken for it`() {
    show(photo(1))
    compose.runOnIdle { scene.stage.close() }
    compose.waitForIdle()
    compose.runOnIdle {
      scene.pictures.inexact = true
      scene.stage.open(TimelineScope.Main(), row(1))
    }
    compose.waitForIdle()
    turn()
    read(photo(1))
    load()
    assertTrue("asked again", row(1) to ImagePurpose.Preview in scene.pictures.asked)
  }

  @Test
  fun `edited in the meantime, it is loaded anew`() {
    show(photo(1))
    val picture = shown()
    turn()
    read(photo(1, edited = true))
    load()
    assertEquals(listOf(row(1) to ImagePurpose.Preview), scene.pictures.asked)
    assertTrue(picture.isRecycled)
  }

  @Test
  fun `it is let go of with its page`() {
    val all = Array(5) { photo(it + 1L) }
    show(*all)
    val picture = shown()
    turn()
    read(*all)
    load()
    repeat(4) {
      compose.onNodeWithTag("viewer-pages").performTouchInput { swipeLeft() }
      compose.waitForIdle()
    }
    assertEquals(row(5), scene.stage.opened?.row)
    assertTrue(picture.isRecycled)
  }

  /** Two fingers, from [from] pixels off the middle to [to]. */
  private fun pinch(from: Float, to: Float) {
    compose.onNodeWithTag("viewer-pages").performTouchInput {
      fun x(off: Float) = Offset(off, 0f)
      pinch(center - x(from), center - x(to), center + x(from), center + x(to))
    }
    compose.waitForIdle()
  }

  @Test
  fun `an original that a zoom brought stays, zoomed out and turned`() {
    show(photo(1))
    repeat(2) { pinch(20f, 180f) }
    val picture = shown(ImagePurpose.Original)
    val asked = scene.pictures.asked.size
    repeat(2) { pinch(190f, 10f) }
    assertEquals("nothing less sharp is loaded for it", asked, scene.pictures.asked.size)
    assertFalse(picture.isRecycled)
    turn()
    read(photo(1))
    load()
    assertEquals(emptyList<Any>(), scene.pictures.asked)
    assertFalse(picture.isRecycled)
  }

  @Test
  fun `turned again and again it is still there`() {
    show(photo(1))
    val picture = shown()
    repeat(3) {
      turn()
      standIns(1)
      read(photo(1))
      assertFalse("turn $it", picture.isRecycled)
    }
  }

  @Test
  fun `after a swipe it is the picture of the photo it came to`() {
    show(photo(1), photo(2))
    compose.onNodeWithTag("viewer-pages").performTouchInput { swipeLeft() }
    compose.waitForIdle()
    assertEquals(row(2), scene.stage.opened?.row)
    turn()
    standIns(1)
    read(photo(1), photo(2))
    assertEquals(row(2), scene.stage.opened?.row)
    assertFalse("of the second", scene.pictures.asked.any { it == row(2) to ImagePurpose.Whole })
  }

  @Test
  fun `another photo does not get it`() {
    show(photo(1), photo(2))
    val picture = shown()
    turn(at = row(2))
    standIns(0)
    assertTrue("it is let go of", picture.isRecycled)
  }

  @Test
  fun `a window that goes for good keeps nothing`() {
    show(photo(1))
    val made = scene.pictures.made.toList()
    compose.runOnIdle { scene.stage.close() }
    compose.waitForIdle()
    assertNull(keeper.take(row(1)))
    assertTrue(made.all { it.isRecycled })
  }

  @Test
  fun `what nobody takes is let go of`() {
    val one = Bitmap.createBitmap(4, 3, Bitmap.Config.ARGB_8888)
    val two = Bitmap.createBitmap(4, 3, Bitmap.Config.ARGB_8888)
    keeper.put(KeptPicture.Kept(row(1), one, 0))
    keeper.put(KeptPicture.Kept(row(2), two, 0))
    assertTrue(one.isRecycled)
    assertNotNull(keeper.take(row(2)))
    assertNull("taken once", keeper.take(row(2)))
    assertFalse("it is its new owner's", two.isRecycled)
  }
}
