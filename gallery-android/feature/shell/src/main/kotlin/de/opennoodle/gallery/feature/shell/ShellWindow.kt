package de.opennoodle.gallery.feature.shell

import androidx.compose.ui.unit.Dp
import de.opennoodle.gallery.core.model.Bar
import androidx.compose.ui.unit.dp

/** How the shell is laid out, by the window and not by the device (4.8): split screen, desktop windows and folds too. */
internal data class ShellWindow(
  /** Room both ways, as on a tablet: Spaces and Albums side by side, and the bar stays as it is. */
  val both: Boolean,
  /** A phone lying down: the bar stands at the side. */
  val rail: Boolean,
) {
  companion object {
    fun of(width: Dp, height: Dp): ShellWindow {
      val both = Bar.isWide(width.value, height.value)
      return ShellWindow(both, rail = !both && width > height && width >= 480.dp)
    }
  }
}
