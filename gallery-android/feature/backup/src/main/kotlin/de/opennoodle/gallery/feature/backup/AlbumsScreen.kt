package de.opennoodle.gallery.feature.backup

import android.text.format.Formatter
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.StatusIcons
import de.opennoodle.gallery.ui.design.components.StepTitle
import de.opennoodle.gallery.ui.design.components.largePageBottom
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring

interface AlbumActions {
  fun choose(choices: Map<DeviceAlbumId, AlbumSelection>)
  fun view(album: DeviceAlbum)

  /** Everything is chosen. Where backup is off, this turns it on. */
  fun done()
  fun back()
}

/** [turnsOn]: the button at the end turns backup on. */
data class AlbumsState(val albums: List<DeviceAlbum>?, val turnsOn: Boolean, val onlyPicked: Boolean = false)

/** Those of folders that have no name are the files in the root of a volume. */
@Composable
internal fun DeviceAlbum.title(): String = name ?: tr(S.backup_root_folder)

private enum class Choice(val selection: AlbumSelection, val icon: ImageVector, val label: StringKey, val state: StringKey, val long: StringKey) {
  Off(AlbumSelection.None, StatusIcons.Remove, S.backup_album_off, S.backup_album_is_off, S.backup_album_is_off),
  On(AlbumSelection.Selected, Icons.Check, S.backup_album_on, S.backup_album_is_on, S.backup_album_on),
  Out(AlbumSelection.Excluded, StatusIcons.Block, S.backup_album_out, S.backup_album_is_out, S.backup_album_out_long),
  ;

  companion object {
    fun of(selection: AlbumSelection) = entries.single { it.selection == selection }
  }
}

/** What to back up, as a page. */
@Composable
fun AlbumsScreen(state: AlbumsState, actions: AlbumActions, modifier: Modifier = Modifier) {
  LargePage(tr(S.backup_what), actions::back, modifier) { Albums(state, actions, PaddingValues(top = largePageTop()), null) }
}

/** The same as the last step of the first run. */
@Composable
internal fun AlbumsStep(state: AlbumsState, actions: AlbumActions, onLater: () -> Unit) {
  Albums(state, actions, PaddingValues(top = largePageTop() - 12.dp), onLater)
}

@Composable
private fun Albums(state: AlbumsState, actions: AlbumActions, padding: PaddingValues, onLater: (() -> Unit)?) {
  val albums = state.albums
  Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).testTag("albums")) {
    LazyColumn(
      Modifier.align(Alignment.TopCenter).widthIn(max = 720.dp).fillMaxSize().testTag("album-list"),
      contentPadding = PaddingValues(18.dp, padding.calculateTopPadding(), 18.dp, largePageBottom() + 120.dp),
    ) {
      if (onLater != null) item(key = "title") {
        Column(Modifier.padding(horizontal = 6.dp)) { StepTitle(tr(S.backup_albums_title), tr(if (state.onlyPicked) S.backup_albums_title_picked else S.backup_albums_title_text)) }
      }
      item(key = "legend") { Legend() }
      if (albums != null && albums.isEmpty()) item(key = "empty") {
        Text(tr(S.backup_no_albums), Modifier.padding(6.dp).testTag("no-albums"), style = MaterialTheme.typography.bodyLarge)
      }
      if (!albums.isNullOrEmpty()) all(albums, actions)
      items(albums.orEmpty(), key = { "${it.id.volume}/${it.id.bucketId}" }) { album -> AlbumRow(album, { actions.choose(mapOf(album.id to it)) }) { actions.view(album) } }
      if (onLater != null) item(key = "later") { QuietButton(tr(S.backup_not_now), "not-now", Modifier.padding(top = 14.dp).fillMaxWidth(), onClick = onLater) }
    }
    if (albums != null) Total(albums, tr(if (state.turnsOn) S.backup_turn_on else S.done), state.turnsOn, actions::done, Modifier.align(Alignment.BottomCenter))
  }
}

/** Every one at once, and what is chosen as chips that take it back. */
private fun LazyListScope.all(albums: List<DeviceAlbum>, actions: AlbumActions) {
  val chosen = albums.filter { it.selection == AlbumSelection.Selected }
  item(key = "all") {
    FlowRow(Modifier.padding(bottom = 4.dp), Arrangement.spacedBy(8.dp)) {
      val rest = albums.filter { it.selection == AlbumSelection.None }
      QuietButton(tr(S.select_all), "select-all", enabled = rest.isNotEmpty()) { actions.choose(rest.associate { it.id to AlbumSelection.Selected }) }
      QuietButton(tr(S.unselect_all), "deselect-all", enabled = chosen.isNotEmpty()) { actions.choose(chosen.associate { it.id to AlbumSelection.None }) }
    }
  }
  if (chosen.size > 1) item(key = "chips") {
    FlowRow(Modifier.padding(bottom = 8.dp).testTag("chips"), Arrangement.spacedBy(8.dp)) {
      for (album in chosen) {
        val label = tr(S.backup_album_remove, "album" to album.title())
        InputChip(
          true, { actions.choose(mapOf(album.id to AlbumSelection.None)) }, { Text(album.title(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
          Modifier.heightIn(min = 48.dp).testTag("chip:${album.id.bucketId}").semantics { contentDescription = label },
          trailingIcon = { Icon(Icons.Close, null, Modifier.size(18.dp)) },
        )
      }
    }
  }
}

@Composable
private fun Legend() {
  val colors = MaterialTheme.colorScheme
  Column(Modifier.padding(start = 6.dp, end = 6.dp, bottom = 12.dp)) {
    Text(tr(S.backup_albums_legend), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 21.sp))
    FlowRow(Modifier.padding(top = 12.dp).clearAndSetSemantics { }, Arrangement.spacedBy(16.dp), Arrangement.spacedBy(6.dp)) {
      for (choice in Choice.entries) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Icon(choice.icon, null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
          Text(tr(choice.label), Modifier.padding(start = 6.dp), color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
        }
      }
    }
  }
}

/** All three choices are always on show; nothing hides behind a second tap. */
@Composable
private fun AlbumRow(album: DeviceAlbum, onChoose: (AlbumSelection) -> Unit, onView: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  val policy = LocalMotionPolicy.current
  // With large text the choices move below the name.
  val large = LocalDensity.current.fontScale > 1.4f
  Column(Modifier.padding(vertical = 6.dp).testTag("album:${album.id.bucketId}")) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      Row(
        Modifier.weight(1f).clip(RoundedCornerShape(20.dp)).clickable(onClickLabel = tr(S.backup_album_view), role = Role.Button, onClick = onView)
          .testTag("view:${album.id.bucketId}"),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Thumb(album.newest?.let { Picture(it, album.newestIsVideo) }, Modifier.size(64.dp).clip(RoundedCornerShape(20.dp)))
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
          FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            Text(album.title(), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (album.isCamera) Text(
              tr(S.backup_suggested), Modifier.background(colors.tertiaryContainer, CircleShape).padding(horizontal = 8.dp, vertical = 2.dp),
              color = colors.onTertiaryContainer, style = MaterialTheme.typography.labelSmall, maxLines = 1,
            )
          }
          Text(
            if (album.mounted) tr(S.backup_album_size, "count" to album.count, "size" to Formatter.formatShortFileSize(LocalContext.current, album.bytes)) else tr(S.backup_card_is_out),
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
          )
          AnimatedContent(album.selection, transitionSpec = { fadeIn(policy.fade()) togetherWith fadeOut(policy.fade(Duration.Instant)) }, label = "state") { selection ->
            Text(
              tr(Choice.of(selection).state), style = MaterialTheme.typography.labelLarge,
              color = when (selection) {
                AlbumSelection.Selected -> colors.primary
                AlbumSelection.Excluded -> colors.error
                AlbumSelection.None -> colors.onSurfaceVariant
              },
            )
          }
        }
      }
      if (!large) Three(album, onChoose)
    }
    if (large) Box(Modifier.padding(start = 78.dp, top = 6.dp, bottom = 8.dp)) { Three(album, onChoose) }
  }
}

/** Off, back up, leave out: a switch with three places and one sliding thumb. */
@Composable
private fun Three(album: DeviceAlbum, onChoose: (AlbumSelection) -> Unit) {
  val colors = MaterialTheme.colorScheme
  val policy = LocalMotionPolicy.current
  val haptics = LocalHaptics.current
  val now = Choice.of(album.selection)
  val place = remember { Animatable(now.ordinal.toFloat()) }
  LaunchedEffect(now) { place.animateTo(now.ordinal.toFloat(), policy.movement(Spring.Dock)) }
  val thumb by animateColorAsState(
    when (now) {
      Choice.On -> colors.primary
      Choice.Out -> colors.errorContainer
      Choice.Off -> colors.surfaceContainerLowest
    },
    policy.fade(), label = "thumb",
  )
  val side = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
  val name = album.title()
  Box(Modifier.clip(CircleShape).background(colors.surfaceContainerHighest).padding(horizontal = 2.dp)) {
    Box(Modifier.padding(4.dp).size(40.dp).graphicsLayer { translationX = place.value * 48.dp.toPx() * side }.background(thumb, CircleShape))
    Row(Modifier.selectableGroup()) {
      for (choice in Choice.entries) {
        val on = now == choice
        val label = "$name: ${tr(choice.long)}"
        Box(
          Modifier.size(48.dp).clip(CircleShape).selectable(on, role = Role.RadioButton) {
            if (!on) {
              haptics.play(if (choice == Choice.On) Haptic.ToggleOn else Haptic.ToggleOff)
              onChoose(choice.selection)
            }
          }.testTag("choice:${album.id.bucketId}:${choice.name}").semantics { contentDescription = label },
          Alignment.Center,
        ) {
          val tint = when {
            !on -> colors.onSurfaceVariant
            choice == Choice.On -> colors.onPrimary
            choice == Choice.Out -> colors.onErrorContainer
            else -> colors.onSurface
          }
          Icon(choice.icon, null, Modifier.size(20.dp), tint = tint)
        }
      }
    }
  }
}

@Composable
private fun Total(albums: List<DeviceAlbum>, button: String, needsOne: Boolean, onDone: () -> Unit, modifier: Modifier) {
  val colors = MaterialTheme.colorScheme
  val haptics = LocalHaptics.current
  val chosen = albums.filter { it.selection == AlbumSelection.Selected }
  val photos = chosen.filter { it.mounted }.sumOf { it.count }
  Surface(
    modifier.padding(start = 16.dp, end = 16.dp, bottom = largePageBottom() - 8.dp).widthIn(max = 520.dp).testTag("total"), RoundedCornerShape(34.dp), colors.surfaceContainerHigh,
    shadowElevation = 10.dp, border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .35f)),
  ) {
    FlowRow(Modifier.fillMaxWidth().padding(start = 22.dp, end = 10.dp, top = 10.dp, bottom = 10.dp), Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
      val words = tr(S.backup_photos, "count" to photos)
      Column(Modifier.padding(end = 12.dp).semantics(mergeDescendants = true) { }) {
        // As the sentence: only the number rolls.
        CompositionLocalProvider(LocalLayoutDirection provides directionOf(words, LocalLayoutDirection.current)) { Row(Modifier.clearAndSetSemantics { contentDescription = words }) {
          val style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold)
          words.split(' ').forEachIndexed { i, word ->
            val text = if (i == 0) word else " $word"
            if (word.any { it.isDigit() }) Rolling(text, style, colors.onSurface) else Text(text, style = style, maxLines = 1)
          }
        } }
        Text(
          if (chosen.isEmpty()) tr(S.backup_pick_one)
          else tr(S.backup_total_albums, "count" to chosen.size, "size" to Formatter.formatShortFileSize(LocalContext.current, chosen.filter { it.mounted }.sumOf { it.bytes })),
          color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
        )
      }
      Button(
        {
          haptics.play(Haptic.Confirm)
          onDone()
        },
        Modifier.heightIn(min = 48.dp).testTag("albums-done"), enabled = chosen.isNotEmpty() || !needsOne,
      ) { Text(button, fontWeight = FontWeight.SemiBold) }
    }
  }
}
