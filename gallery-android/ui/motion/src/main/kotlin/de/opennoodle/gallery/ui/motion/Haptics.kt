package de.opennoodle.gallery.ui.motion

import android.annotation.SuppressLint
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView

/** The app's haptic effects. [constant] is the platform's, with a fallback for the Android versions that lack it. */
enum class Haptic {
  Tick, FastTick, DragStart, ThresholdOn, ThresholdOff, ToggleOn, ToggleOff, Confirm, Reject, LongPress, End;

  // Lint does not follow the version check through the parameter; MotionTest does, for every version.
  @SuppressLint("InlinedApi")
  fun constant(sdk: Int = Build.VERSION.SDK_INT): Int {
    val hasSegmentTicks = sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
    return when (this) {
      Tick -> if (hasSegmentTicks) HapticFeedbackConstants.SEGMENT_TICK else HapticFeedbackConstants.CLOCK_TICK
      FastTick ->
        if (hasSegmentTicks) HapticFeedbackConstants.SEGMENT_FREQUENT_TICK else HapticFeedbackConstants.TEXT_HANDLE_MOVE
      DragStart -> if (hasSegmentTicks) HapticFeedbackConstants.DRAG_START else HapticFeedbackConstants.GESTURE_START
      ThresholdOn ->
        if (hasSegmentTicks) HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE else HapticFeedbackConstants.GESTURE_START
      ThresholdOff ->
        if (hasSegmentTicks) HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE else HapticFeedbackConstants.GESTURE_END
      ToggleOn -> if (hasSegmentTicks) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.CONTEXT_CLICK
      ToggleOff -> if (hasSegmentTicks) HapticFeedbackConstants.TOGGLE_OFF else HapticFeedbackConstants.CLOCK_TICK
      Confirm -> HapticFeedbackConstants.CONFIRM
      Reject -> HapticFeedbackConstants.REJECT
      LongPress -> HapticFeedbackConstants.LONG_PRESS
      End -> HapticFeedbackConstants.GESTURE_END
    }
  }
}

/** The only place that vibrates. The system setting is respected by the platform, the app's own switch by [enabled]. */
class Haptics(private val view: View?, private val enabled: () -> Boolean = { true }) {
  fun play(haptic: Haptic) {
    if (enabled()) view?.performHapticFeedback(haptic.constant())
  }
}

val LocalHaptics = compositionLocalOf { Haptics(null) }

@Composable
fun rememberHaptics(enabled: () -> Boolean = { true }): Haptics {
  val view = LocalView.current
  return remember(view, enabled) { Haptics(view, enabled) }
}
