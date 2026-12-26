package de.opennoodle.gallery.feature.viewer

import android.content.Context
import android.os.Build
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.ViewerSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.util.ReflectionHelpers

/** What the viewer's video is drawn into, and when it is seen (#1475). That it is really seen is `HdrVideoOnDeviceTest`'s. */
@RunWith(AndroidJUnit4::class)
class VideoViewTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val clips = FakeClips()
  private lateinit var scene: Scene
  private val view: View get() = clips.made.single().into!!

  private fun show() {
    compose.setContent {
      val scope = rememberCoroutineScope()
      Window {
        val made = remember { Scene(scope, given = clips).also { scene = it; it.settings.value = ViewerSettings(loop = false) } }
        ViewerOverlay(made.stage, { made.covers = it })
      }
    }
    compose.runOnIdle {
      val film = photo(1, kind = AssetKind.Video)
      scene.timelines.show(film)
      scene.stage.open(TimelineScope.Main(), film.ref.row)
    }
    compose.waitForIdle()
  }

  private fun frame() {
    compose.runOnIdle { clips.made.single().listener!!.onFrame() }
    compose.waitForIdle()
  }

  @Test
  fun `a view that shows HDR from Android 14 on, and the one before it below`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val now = Build.VERSION.SDK_INT
    try {
      ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 33)
      assertTrue(videoView(context) is TextureView)
      ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 34)
      assertTrue(videoView(context) is SurfaceView)
    } finally {
      ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", now)
    }
  }

  @Test
  fun `the viewer plays into that view`() {
    show()
    assertTrue("$view", view is SurfaceView)
  }

  @Test
  fun `it is seen from its first frame on, not before`() {
    show()
    assertEquals(0f, view.alpha)
    frame()
    assertEquals(1f, view.alpha)
  }

  @Test
  fun `dragged it gives way to its poster, and let go it is back`() {
    show()
    frame()
    val pages = compose.onNodeWithTag("viewer-pages")
    pages.performTouchInput {
      down(center)
      repeat(4) { moveBy(Offset(0f, 15f)) }
    }
    compose.waitForIdle()
    assertEquals("a finger moves it", 0f, view.alpha)
    pages.performTouchInput {
      moveBy(Offset(0f, -10f), delayMillis = 500)
      up()
    }
    compose.waitForIdle()
    assertEquals("the viewer is still open", row(1), scene.stage.opened?.row)
    assertEquals(1f, view.alpha)
  }
}
