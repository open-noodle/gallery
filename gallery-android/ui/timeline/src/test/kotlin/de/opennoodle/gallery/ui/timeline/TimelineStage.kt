package de.opennoodle.gallery.ui.timeline

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.ui.design.strings.AppLocale
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.design.theme.ThemeMode
import de.opennoodle.gallery.ui.design.theme.ThemeSettings
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy

/** A grid as a page shows it, with everything that can be different about it. */
internal class TimelineStage {
  val fake = FakePictures()
  var snapshot by mutableStateOf<IndexSnapshot?>(null)
  var list by mutableStateOf<Any>("main")
  var options by mutableStateOf(TimelineOptions())
  var room by mutableStateOf(GridRoom(24.dp, 16.dp, 72.dp, 100.dp))
  var lane by mutableStateOf<(@Composable () -> Unit)?>(null)
  var isShown by mutableStateOf(true)
  var reduced by mutableStateOf(false)
  var uploads by mutableStateOf<TileUploads>(TileUploads.Nothing)
  var facts by mutableStateOf<FactsLoader?>(null)
  val selection = RowSelection()
  var selected by mutableLongStateOf(0L)
  var listener by mutableStateOf<GridListener>(object : GridListener {})

  /** The header and the bar the room is left for, drawn over the grid as a page would. */
  var bars by mutableStateOf(false)
  var dynamic by mutableStateOf(false)
  var seeThroughTop by mutableStateOf(false)
  lateinit var state: TimelineState

  @Composable
  fun Show(size: DpSize = DpSize(411.dp, 900.dp), dark: Boolean = false, language: String = "en", fontScale: Float = 1f) {
    val loader = rememberStringsLoader()
    val locale = AppLocale(language)
    val density = LocalDensity.current
    CompositionLocalProvider(
      LocalStrings provides loader.load(locale),
      LocalMotionPolicy provides if (reduced) MotionPolicy.Reduced else MotionPolicy.Full,
      LocalHaptics provides Haptics(null),
      LocalLayoutDirection provides if (locale.isRightToLeft) LayoutDirection.Rtl else LayoutDirection.Ltr,
      LocalDensity provides Density(density.density, fontScale),
    ) {
      GalleryTheme(ThemeSettings(if (dark) ThemeMode.Dark else ThemeMode.Light, dynamic = dynamic)) {
        Box(Modifier.requiredSize(size).background(MaterialTheme.colorScheme.surface).testTag("window")) {
          state = rememberTimelineState()
          if (isShown) Timeline(
            state, snapshot, fake.pictures, list, Modifier.fillMaxSize().testTag("grid"), room, options, facts, selection, selected, uploads, null, listener, lane = lane, seeThroughTop = seeThroughTop,
          )
          if (bars) {
            val bar = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = .92f)
            Box(Modifier.fillMaxWidth().height(room.topInset + room.head).background(bar))
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(room.bottomInset + room.foot).background(bar))
          }
        }
      }
    }
  }
}
