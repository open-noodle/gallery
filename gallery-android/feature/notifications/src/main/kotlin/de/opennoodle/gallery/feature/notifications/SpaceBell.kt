package de.opennoodle.gallery.feature.notifications

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.StatusIcons
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr

/** A space's own setting, as the bell on its page shows it. [masterOn]: "New photos in a space" is on. */
data class BellState(val on: Boolean, val mutedUntil: Long?, val masterOn: Boolean, val now: Long) {
  val isMuted: Boolean get() = mutedUntil != null && mutedUntil > now

  /** What it is now, as it rings. */
  val rings: Boolean get() = masterOn && on && !isMuted
}

/** On a space's page: on, off, or muted until a day. A tap turns it off when it rings, else on and no longer muted. */
@Composable
fun SpaceBell(state: BellState, dateOf: (Long) -> String, onChange: (Boolean) -> Unit) {
  val said = when {
    !state.masterOn -> tr(S.notify_turned_off_in_settings)
    state.isMuted -> tr(S.notify_muted_until, "date" to dateOf(state.mutedUntil!!))
    else -> null
  }
  RoundButton(
    if (state.rings) StatusIcons.NotificationsActive else StatusIcons.NotificationsOff, tr(S.notify_space_bell), "space-bell",
    Modifier.semantics { said?.let { stateDescription = it } }, enabled = state.masterOn,
  ) { onChange(!state.rings) }
}
