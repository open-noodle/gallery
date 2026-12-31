package de.opennoodle.gallery.ui.motion

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.ui.MotionDurationScale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionTest {
  @Test
  fun `light passes over a loading grid every 1600 ms, and never under reduced motion`() {
    assertEquals(null, MotionPolicy.Reduced.shimmer<Float>())
    val light = MotionPolicy.Full.shimmer<Float>()!!
    assertEquals(SHIMMER_MILLIS, (light.animation as TweenSpec<Float>).durationMillis)
  }

  @Test
  fun `the springs are the table of tokens`() {
    assertEquals(
      mapOf(
        "Flight" to (.64f to 1050f), "Landing" to (1f to 1050f), "Photo" to (.82f to 380f), "Density" to (.86f to 420f), "Recoil" to (.75f to 420f), "Depth" to (.9f to 260f),
        "Dock" to (.68f to 240f), "Gentle" to (.635f to 300f), "Snappy" to (.69f to 600f), "Bouncy" to (.41f to 380f),
        "ChromeIn" to (.7f to 420f), "ChromeOut" to (1f to 500f), "Bloom" to (.6f to 140f), "Fade" to (1f to 1600f),
      ),
      Spring.entries.associate { it.name to (it.damping to it.stiffness) },
    )
  }

  @Test
  fun `the durations are the table of tokens`() {
    assertEquals(
      mapOf(
        "Instant" to 90, "Quick" to 160, "Base" to 240, "Slow" to 400, "PageFade" to 320, "Wave" to 520, "Send" to 560,
        "Burst" to 780, "Confetti" to 1100,
      ),
      Duration.entries.associate { it.name to it.millis },
    )
  }

  @Test
  fun `movement uses the token, and ends at once when motion is reduced`() {
    for (spring in Spring.entries) {
      val spec = MotionPolicy.Full.movement<Float>(spring) as SpringSpec<Float>
      assertEquals(spring.damping to spring.stiffness, spec.dampingRatio to spec.stiffness)
      assertTrue(MotionPolicy.Reduced.movement<Float>(spring) is SnapSpec<Float>)
    }
    assertEquals(400, (MotionPolicy.Full.movement<Float>(Duration.Slow) as TweenSpec<Float>).durationMillis)
    assertTrue(MotionPolicy.Reduced.movement<Float>(Duration.Slow) is SnapSpec<Float>)
  }

  @Test
  fun `a movement is over once what is left of it can't be seen`() {
    val spec = MotionPolicy.Full.movement(Spring.Photo, visible = 1f) as SpringSpec<Float>
    assertEquals(Spring.Photo.damping to Spring.Photo.stiffness, spec.dampingRatio to spec.stiffness)
    assertEquals(1f, spec.visibilityThreshold)
    assertEquals("the system's own, if nothing is said", null, (MotionPolicy.Full.movement<Float>(Spring.Photo) as SpringSpec<Float>).visibilityThreshold)
    assertTrue(MotionPolicy.Reduced.movement(Spring.Photo, visible = 1f) is SnapSpec<Float>)
  }

  @Test
  fun `the mark swirls for 1100 ms eased in and out, and with less motion it fades for 160 ms`() {
    val full = MotionPolicy.Full.swirl<Float>() as TweenSpec<Float>
    assertEquals(1100, full.durationMillis)
    assertEquals(.5f, full.easing.transform(.5f), .01f)
    assertTrue("slow at the start", full.easing.transform(.1f) < .05f)
    assertTrue("slow at the end", full.easing.transform(.9f) > .95f)
    assertEquals(160, (MotionPolicy.Reduced.swirl<Float>() as TweenSpec<Float>).durationMillis)
  }

  @Test
  fun `back at the top the mark comes at once, in 650 ms as on iOS, fast at the start, and with less motion the same fade`() {
    val back = MotionPolicy.Full.swirlHome<Float>() as TweenSpec<Float>
    assertEquals(650, back.durationMillis)
    // The mark plays from 0.4 of the way: within the first sixth, not after half a second.
    assertTrue("fast at the start", back.easing.transform(1f / 6) > .4f)
    assertTrue("settles at the end", back.easing.transform(.9f) > .99f)
    assertEquals(160, (MotionPolicy.Reduced.swirlHome<Float>() as TweenSpec<Float>).durationMillis)
  }

  @Test
  fun `fades stay when motion is reduced, at most quick`() {
    assertEquals(1600f, (MotionPolicy.Full.fade<Float>() as SpringSpec<Float>).stiffness)
    assertEquals(160, (MotionPolicy.Reduced.fade<Float>() as TweenSpec<Float>).durationMillis)
    fun millis(policy: MotionPolicy, duration: Duration) = (policy.fade<Float>(duration) as TweenSpec<Float>).durationMillis
    for (duration in Duration.entries) {
      assertEquals(duration.millis, millis(MotionPolicy.Full, duration))
      assertEquals(minOf(duration.millis, Duration.Quick.millis), millis(MotionPolicy.Reduced, duration))
    }
  }

  @Test
  fun `a fade runs at full speed although the system's animation scale is 0`() = runTest {
    val system = object : MotionDurationScale {
      override val scaleFactor get() = 0f
    }
    withContext(system) {
      assertEquals(1f, MotionPolicy.Reduced.fading { currentCoroutineContext()[MotionDurationScale]?.scaleFactor })
      assertEquals(0f, MotionPolicy.Full.fading { currentCoroutineContext()[MotionDurationScale]?.scaleFactor })
    }
  }

  @Test
  fun `every haptic has an effect on every supported Android version, and newer ones are not used on older`() {
    // Constants 22 to 27 (toggles, gesture thresholds, segment ticks, drag start) came with API 34.
    val since34 = setOf(
      HapticFeedbackConstants.TOGGLE_ON, HapticFeedbackConstants.TOGGLE_OFF,
      HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE, HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE,
      HapticFeedbackConstants.SEGMENT_TICK, HapticFeedbackConstants.SEGMENT_FREQUENT_TICK, HapticFeedbackConstants.DRAG_START,
    )
    for (haptic in Haptic.entries) {
      for (sdk in 30..33) assertTrue("$haptic on $sdk", haptic.constant(sdk) !in since34)
      for (sdk in 30..37) assertTrue("$haptic on $sdk", haptic.constant(sdk) >= 0)
    }
    assertEquals(since34, Haptic.entries.map { it.constant(34) }.filter { it in since34 }.toSet())
    assertEquals(HapticFeedbackConstants.CONFIRM, Haptic.Confirm.constant(30))
    assertEquals(HapticFeedbackConstants.REJECT, Haptic.Reject.constant(30))
  }
}
