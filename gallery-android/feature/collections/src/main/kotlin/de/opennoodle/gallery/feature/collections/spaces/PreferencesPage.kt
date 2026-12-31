package de.opennoodle.gallery.feature.collections.spaces

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.SpaceOperation
import de.opennoodle.gallery.feature.collections.CollectionIcons
import de.opennoodle.gallery.feature.collections.CollectionPage
import de.opennoodle.gallery.feature.collections.Note
import de.opennoodle.gallery.feature.collections.OfflineMark
import de.opennoodle.gallery.feature.collections.bottomRoom
import de.opennoodle.gallery.ui.design.components.SkeletonRows
import de.opennoodle.gallery.ui.design.components.SwitchRow
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.launch

/**
 * "Your preferences": what the viewer chooses for themselves in a space, whatever their role: their timeline, and what of theirs the
 * other members see. Each switch saves at once, and goes back with a message when the server refuses.
 */
@Composable
fun PreferencesPage(model: SpaceModel, onBack: () -> Unit) {
  val state by model.state.collectAsStateWithLifecycle()
  val messages = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()
  val strings = LocalStrings.current
  LaunchedEffect(model) { model.visit() }
  val access = state.access(SpaceOperation.SetPreferences)
  CollectionPage(tr(S.spaces_your_preferences), onBack, messages = messages, actions = { if (!state.context.isOnline) OfflineMark() }) {
    when {
      state.space == null && !state.isRead -> SkeletonRows(64.dp)
      state.space == null || access == CollectionAccess.Hidden -> Note(CollectionIcons.Group, tr(S.spaces_space_gone), null, "preferences-missing")
      else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = bottomRoom()).testTag("preferences")) {
        Text(
          tr(S.spaces_your_preferences_description), Modifier.padding(horizontal = 18.dp, vertical = 8.dp), MaterialTheme.colorScheme.onSurfaceVariant,
          style = MaterialTheme.typography.bodyMedium,
        )
        for (choice in state.choices) {
          SwitchRow(
            null, tr(choice.title), tr(choice.about), state.isOn(choice), "preference:${choice.name}",
            enabled = access == CollectionAccess.Allowed && !state.isChoosing,
          ) { on ->
            scope.launch {
              messages.currentSnackbarData?.dismiss()
              if (!model.choose(choice, on).isSuccess) messages.showSnackbar(strings.get(choice.refused))
            }
          }
        }
      }
    }
  }
}

private val SpaceChoice.title: StringKey get() = when (this) {
  SpaceChoice.Timeline -> S.spaces_show_on_timeline
  SpaceChoice.PersonNames -> S.spaces_share_person_metadata
  SpaceChoice.Favorites -> S.spaces_share_favorites
}

private val SpaceChoice.about: StringKey get() = when (this) {
  SpaceChoice.Timeline -> S.spaces_show_on_timeline_description
  SpaceChoice.PersonNames -> S.spaces_share_person_metadata_description
  SpaceChoice.Favorites -> S.spaces_share_favorites_description
}

private val SpaceChoice.refused: StringKey get() = when (this) {
  SpaceChoice.Timeline -> S.space_album_timeline_update_failed
  SpaceChoice.PersonNames -> S.errors_unable_to_update_person_metadata_sharing
  SpaceChoice.Favorites -> S.errors_unable_to_update_favorites_sharing
}
