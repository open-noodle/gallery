package de.opennoodle.gallery.feature.folders

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DarkMode
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.LayoutDirection
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.then
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.image.BitmapGraphics
import de.opennoodle.gallery.core.image.ImageBudgets
import de.opennoodle.gallery.core.image.Pages
import de.opennoodle.gallery.core.image.Squares
import de.opennoodle.gallery.core.image.Tiles
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import de.opennoodle.gallery.ui.timeline.GridPictures
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation

val Phone = DpSize(412.dp, 915.dp)
val Tablet = DpSize(1280.dp, 800.dp)

@Composable
fun Window(size: DpSize = Phone, dark: Boolean = false, fontScale: Float = 1f, language: String = "en", content: @Composable () -> Unit) {
  DeviceConfigurationOverride(
    DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(fontScale) then DeviceConfigurationOverride.DarkMode(dark) then
      DeviceConfigurationOverride.Locales(LocaleList(language)) then
      DeviceConfigurationOverride.LayoutDirection(if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr),
  ) {
    ProvideStrings(rememberStringsLoader()) {
      CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
        GalleryTheme { Box(Modifier.testTag("window")) { content() } }
      }
    }
  }
}

/** Pictures that never come: tiles keep their colors. [made] counts the grids, [closed] those that were given back. */
class StillPictures : FolderPictures {
  private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
  private val squares = Squares(BitmapGraphics)
  var made = 0
  val grids = ArrayList<GridPictures>()

  private fun tiles(onReady: () -> Unit) =
    Tiles(scope, BitmapGraphics, { emptyList() }, { _, _, _ -> awaitCancellation() }, BitmapGraphics::hash, squares, Dispatchers.Unconfined, { 0 }, 1, onReady = onReady)

  override fun grid(details: suspend (List<de.opennoodle.gallery.core.model.RowKey>) -> List<de.opennoodle.gallery.core.api.AssetDetails>): GridPictures {
    made++
    return GridPictures(
      { Pages(scope, BitmapGraphics, { emptyList() }, { _, _, _ -> awaitCancellation() }, squares, Dispatchers.Unconfined, { 0 }, 1, onReady = it) }, ::tiles,
      ImageBudgets.of(8L shl 30, false),
    ).also { grids += it }
  }
}
