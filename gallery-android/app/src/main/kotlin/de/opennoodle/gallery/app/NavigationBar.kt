package de.opennoodle.gallery.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.model.Bar
import de.opennoodle.gallery.core.model.BarOffers
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.rest.cleanup.Support

/** The window has room both ways, as the shell decides it: the wide bar is the one shown, and arranged. */
@Composable
internal fun isWideWindow(): Boolean {
  val size = LocalWindowInfo.current.containerSize
  val density = LocalDensity.current.density
  return Bar.isWide(size.width / density, size.height / density)
}

/** Cleanup's probe found it on the server; false until it has. */
@Composable
internal fun rememberHasCleanup(core: AppCore): Boolean {
  val hub by core.cleanup.collectAsStateWithLifecycle()
  val support = hub?.support?.collectAsStateWithLifecycle()?.value
  return support is Support.Supported
}

/** The tabs of the bar as the shell shows them (spec 6), without Search. */
internal fun barTabs(settings: AppSettings, capabilities: Capabilities, hasCleanup: Boolean, wide: Boolean): List<Tab> =
  Bar.tabs(Bar.parse(if (wide) settings.barWide else settings.bar), wide, settings.spacesInDock, BarOffers.of(capabilities, hasCleanup))
