package de.opennoodle.gallery.ui.timeline.overview

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.TimelineAnchor
import de.opennoodle.gallery.core.api.anchorAt
import de.opennoodle.gallery.core.api.positionOf
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.Strings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.ColorPreset
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.design.theme.ThemeSettings
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import kotlinx.coroutines.Dispatchers

/** Stands where slice 13b's grid will: knows its place, and counts what it is asked. */
internal class FakeAll(var snapshot: () -> IndexSnapshot?) : AllPhotos {
  var at = 0
  val shown = ArrayList<Int>()
  override fun position(): TimelineAnchor? = snapshot()?.takeIf { it.size > 0 }?.let { it.anchorAt(at.coerceIn(0, it.size - 1), 7) }
  override fun show(row: RowKey, day: Int) {
    at = snapshot()!!.positionOf(TimelineAnchor(row, day, 0))
    shown += at
  }
}

internal class Stage(list: IndexSnapshot?) {
  var snapshot by mutableStateOf(list)
  var list by mutableStateOf<Any>("Both")
  val state = OverviewState()
  var kept = state
  val all = FakeAll { snapshot }
  val years = FakeCovers()
  val months = FakeCovers()
  var flags by mutableStateOf(OverviewFlags())
  var reduced by mutableStateOf(false)
  var isCovered = false
  var taps = 0
  var strings: Strings? = null
  var size by mutableStateOf(DpSize(411.dp, 900.dp))
  var dark = false
  var language = "en"
  var fontScale = 1f
  val scrolled = ArrayList<Float>()

  fun clock(now: () -> Long) {
    years.now = now
    months.now = now
  }

  /** [restored]: whoever keeps it, as a screen that comes back does. */
  @Composable
  fun Show(restored: OverviewState? = null, beside: @Composable (OverviewIndex?) -> Unit = {}) {
    val context = LocalView.current.context
    // A phone without right-to-left support in its manifest is forced to the left.
    context.applicationInfo.flags = context.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
    DeviceConfigurationOverride(
      DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(fontScale) then
        DeviceConfigurationOverride.DarkMode(dark) then DeviceConfigurationOverride.Locales(LocaleList(language)) then
        DeviceConfigurationOverride.LayoutDirection(if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr),
    ) {
      val view = LocalView.current
      ProvideStrings(rememberStringsLoader()) {
        CompositionLocalProvider(LocalMotionPolicy provides if (reduced) MotionPolicy.Reduced else MotionPolicy.Full, LocalHaptics provides Haptics(view)) {
          GalleryTheme(ThemeSettings(preset = ColorPreset.Indigo)) { Layers(restored ?: state, beside) }
        }
      }
    }
  }

  @Composable
  private fun Layers(state: OverviewState, beside: @Composable (OverviewIndex?) -> Unit) {
    kept = state
    val index = rememberOverviewIndex(snapshot, Dispatchers.Unconfined)
    strings = LocalStrings.current
    beside(index)
    val listener = remember { object : OverviewListener { override fun onScrolled(by: Float, offset: Float, atEnd: Boolean) { scrolled += by } } }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).testTag("window")) {
      TimelineLayers(
        state, index, years.tiles, months.tiles, list, Modifier.fillMaxSize(), OverviewRoom(24.dp, 24.dp, 72.dp, 96.dp), flags, listener, allPhotos = all,
      ) { covered ->
        isCovered = covered
        Box(Modifier.fillMaxSize().background(Color(0xff88aa99)).testTag("all").clickable { taps++ })
      }
    }
  }
}
