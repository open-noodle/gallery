package de.opennoodle.gallery.ui.design

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalView
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import org.robolectric.Shadows.shadowOf

/** What every screen stands in. */
@Composable
fun Host(reduced: Boolean = false, onView: (View) -> Unit = {}, content: @Composable () -> Unit) {
  val view = LocalView.current
  onView(view)
  ProvideStrings(rememberStringsLoader()) {
    CompositionLocalProvider(LocalMotionPolicy provides if (reduced) MotionPolicy.Reduced else MotionPolicy.Full, LocalHaptics provides Haptics(view)) {
      GalleryTheme(content = content)
    }
  }
}

/** The last effect played, or -1. */
val View.lastHaptic: Int get() = shadowOf(this).lastHapticFeedbackPerformed()
