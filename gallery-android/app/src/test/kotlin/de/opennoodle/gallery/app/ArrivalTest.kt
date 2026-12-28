package de.opennoodle.gallery.app

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/** The app fades in once, and is there at once in a window that is made again (the phone turned). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ArrivalTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private fun seen(): Int = compose.runOnUiThread {
    val view = compose.activity.window.decorView
    val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
    PixelCopy.request(compose.activity.window, picture, { }, Handler(Looper.getMainLooper()))
    picture.getPixel(view.width / 2, view.height / 2)
  }

  @Test
  fun `it fades in once, and not again when the phone turns`() {
    var isThere by mutableStateOf(true)
    fun putThere(there: Boolean) = compose.runOnUiThread {
      isThere = there
      Snapshot.sendApplyNotifications()
    }
    compose.mainClock.autoAdvance = false
    compose.setContent {
      val saved = rememberSaveableStateHolder()
      CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Full) {
        if (isThere) {
          saved.SaveableStateProvider("the app") { Arrival(Modifier) { Box(Modifier.fillMaxSize().background(Color.Red)) } }
        }
      }
    }
    compose.mainClock.advanceTimeByFrame()
    assertNotEquals("it fades in", Color.Red.toArgb(), seen())
    compose.mainClock.advanceTimeBy(2_000)
    assertEquals("it is there", Color.Red.toArgb(), seen())
    putThere(false)
    compose.mainClock.advanceTimeBy(100)
    assertNotEquals("the window is gone", Color.Red.toArgb(), seen())
    putThere(true)
    // The first frame puts it together; it is drawn from then on.
    compose.mainClock.advanceTimeByFrame()
    val frames = List(8) {
      compose.mainClock.advanceTimeByFrame()
      seen()
    }
    assertEquals("there in every frame of the next window", listOf(Color.Red.toArgb()), frames.distinct())
  }
}
