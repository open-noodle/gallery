package de.opennoodle.gallery.feature.widget

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.PageBar
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics

internal class AlbumRow(val id: RemoteId, val name: String)

internal sealed interface ConfigureState {
  data object Loading : ConfigureState

  /** The widget can be added nonetheless, and says the same. */
  data object SignedOut : ConfigureState
  class Ready(val albums: List<AlbumRow>) : ConfigureState
}

/** [albums] were synced, so this works without the server. */
internal fun configureState(signedIn: Boolean, albums: List<Album>?): ConfigureState = when {
  !signedIn -> ConfigureState.SignedOut
  albums == null -> ConfigureState.Loading
  else -> ConfigureState.Ready(albums.map { AlbumRow(it.id, ServerText.line(it.name)) }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }))
}

/** An album that is not there any more is as if none had been chosen. */
internal fun WidgetSettings.among(albums: List<AlbumRow>): WidgetSettings {
  val choice = choice
  return if (choice is PhotoChoice.Album && albums.none { it.id == choice.id }) copy(choice = PhotoChoice.All) else this
}

@Composable
internal fun ConfigureScreen(
  state: ConfigureState, settings: WidgetSettings, onChange: (WidgetSettings) -> Unit, onDone: () -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier,
) {
  Surface(modifier.fillMaxSize().semantics { testTagsAsResourceId = true }, color = MaterialTheme.colorScheme.surface) {
    Column(Modifier.safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
      @Suppress("DEPRECATION") PageBar(tr(S.widget_random_title), onBack)
      when (state) {
        ConfigureState.Loading -> {
          val loading = tr(S.loading)
          Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator(Modifier.semantics { contentDescription = loading }) }
        }
        ConfigureState.SignedOut -> Column(Modifier.page().weight(1f).padding(24.dp), Arrangement.spacedBy(24.dp, Alignment.CenterVertically)) {
          Text(tr(S.widget_sign_in), Modifier.fillMaxWidth().testTag("signed-out"), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
          MainButton(tr(S.done), onDone, Modifier.testTag("done"))
        }
        is ConfigureState.Ready -> Ready(state.albums, settings.among(state.albums), onChange, onDone, Modifier.page().weight(1f))
      }
    }
  }
}

private fun Modifier.page() = widthIn(max = 528.dp).fillMaxWidth()

@Composable
private fun Ready(albums: List<AlbumRow>, settings: WidgetSettings, onChange: (WidgetSettings) -> Unit, onDone: () -> Unit, modifier: Modifier) {
  fun choose(choice: PhotoChoice) = onChange(settings.copy(choice = choice))
  LazyColumn(modifier.testTag("choices").selectableGroup()) {
    item("all") { Choice(tr(S.all_photos), settings.choice == PhotoChoice.All, "all") { choose(PhotoChoice.All) } }
    item("favorites") { Choice(tr(S.favorites), settings.choice == PhotoChoice.Favorites, "favorites") { choose(PhotoChoice.Favorites) } }
    if (albums.isNotEmpty()) item("heading") {
      Text(
        tr(S.albums), Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary,
      )
    }
    items(albums, { "${it.id}" }) { album ->
      Choice(album.name, settings.choice == PhotoChoice.Album(album.id), "album:${album.name}") { choose(PhotoChoice.Album(album.id)) }
    }
    // With large type a fixed foot would leave no room for the list.
    item("name") {
      Column {
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        ShowName(settings, onChange)
        Text(
          tr(S.widget_album_empty_hint), Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
          style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
  MainButton(tr(S.save), onDone, Modifier.page().padding(horizontal = 24.dp, vertical = 12.dp).testTag("done"))
}

@Composable
private fun Choice(title: String, selected: Boolean, tag: String, onClick: () -> Unit) {
  val haptics = LocalHaptics.current
  Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).selectable(selected, role = Role.RadioButton) {
      haptics.play(Haptic.Tick)
      onClick()
    }.testTag(tag).padding(horizontal = 24.dp, vertical = 8.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
  ) {
    RadioButton(selected, null)
    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
  }
}

/** All photos have no name to show. */
@Composable
private fun ShowName(settings: WidgetSettings, onChange: (WidgetSettings) -> Unit) {
  val haptics = LocalHaptics.current
  val enabled = settings.choice != PhotoChoice.All
  Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(settings.showName, enabled, Role.Switch) {
      haptics.play(if (it) Haptic.ToggleOn else Haptic.ToggleOff)
      onChange(settings.copy(showName = it))
    }.testTag("show-name").padding(horizontal = 24.dp, vertical = 8.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
  ) {
    Text(tr(S.widget_show_album_name), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
    Switch(settings.showName, null, Modifier.clearAndSetSemantics { }, enabled = enabled)
  }
}
