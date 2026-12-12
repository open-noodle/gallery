package de.opennoodle.gallery.ui.timeline

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.design.theme.ThemeMode
import de.opennoodle.gallery.ui.design.theme.ThemeSettings
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The squares a page shows while its photos load: at the density they will come at, with light passing over them. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h900dp-mdpi")
class GridSkeletonTest {
  @get:Rule val compose = createComposeRule()

  @Composable
  private fun Stage(dark: Boolean = false, reduced: Boolean = false, rtl: Boolean = false, size: DpSize = DpSize(411.dp, 600.dp), content: @Composable () -> Unit) {
    CompositionLocalProvider(
      LocalMotionPolicy provides if (reduced) MotionPolicy.Reduced else MotionPolicy.Full,
      LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
    ) {
      GalleryTheme(ThemeSettings(if (dark) ThemeMode.Dark else ThemeMode.Light, dynamic = false)) {
        Box(Modifier.requiredSize(size).background(MaterialTheme.colorScheme.surface).testTag("window")) { content() }
      }
    }
  }

  @Test fun `it draws at the density it is given, with light passing over it`() {
    compose.setContent { Stage { GridSkeleton(4, Modifier.testTag("skeleton"), head = 120.dp) } }
    compose.onNodeWithTag("skeleton").assert(SemanticsMatcher.expectValue(SkeletonLevel, 4)).assert(SemanticsMatcher.expectValue(SkeletonLight, true))
  }

  @Test fun `under reduced motion the squares stay and no light passes`() {
    compose.setContent { Stage(reduced = true) { GridSkeleton(2, Modifier.testTag("skeleton")) } }
    compose.onNodeWithTag("skeleton").assert(SemanticsMatcher.expectValue(SkeletonLight, false))
  }

  @Test fun `a load that ends at once shows nothing of it`() {
    compose.mainClock.autoAdvance = false
    var view: android.view.View? = null
    compose.setContent {
      view = androidx.compose.ui.platform.LocalView.current
      Stage(reduced = true, size = DpSize(200.dp, 200.dp)) { GridSkeleton(2, Modifier.testTag("skeleton")) }
    }
    fun colors(): Int {
      val bitmap = android.graphics.Bitmap.createBitmap(200, 200, android.graphics.Bitmap.Config.ARGB_8888)
      compose.runOnUiThread { view!!.draw(android.graphics.Canvas(bitmap)) }
      val pixels = IntArray(200 * 200)
      bitmap.getPixels(pixels, 0, 200, 0, 0, 200, 200)
      return pixels.distinct().size
    }
    compose.mainClock.advanceTimeBy(100)
    assertEquals("only the ground at first", 1, colors())
    compose.mainClock.advanceTimeBy(600)
    assertTrue("then the squares", colors() > 1)
  }

  private fun picture(name: String, dark: Boolean = false, rtl: Boolean = false, level: Int = 2, light: Float? = .45f) {
    compose.setContent { Stage(dark = dark, rtl = rtl, size = DpSize(411.dp, 900.dp)) { SkeletonCells(level, 96.dp, light?.let { { it } }) } }
    compose.waitForIdle()
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    compose.onNodeWithTag("window").captureRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
  }

  @Test fun loading() = picture("loading")
  @Test fun loadingDark() = picture("loading-dark", dark = true)
  @Test fun loadingDense() = picture("loading-level-4", level = 4)
  @Test fun loadingRightToLeft() = picture("loading-rtl", rtl = true)
  @Test fun loadingStill() = picture("loading-still", light = null)
}
