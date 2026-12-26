package de.opennoodle.gallery.feature.memories

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.Sheet
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.launch

/** Which music plays under the recap or the memory, or none. It plays while one chooses. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecapMusicSheet(music: RecapMusic, onDismiss: () -> Unit) {
  val scope = rememberCoroutineScope()
  val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) scope.launch { music.add(uri) } }
  val pick = { open.launch(arrayOf("audio/*", "application/ogg")) }
  Sheet(tr(S.recap_music), onDismiss) {
    Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()).selectableGroup()) {
      music.suited?.let { Choice(MemoryIcons.Memories, tr(S.memory_music_picked), it.words().first, PICKED, music.isPicked, onClick = music::choosePicked) }
      val chosen = if (music.isPicked) null else music.chosen
      for (track in music.tracks) {
        val (name, mood) = track.words()
        Choice(MemoryIcons.Music, name, mood, track.id, chosen == track) { music.choose(track) }
      }
      val own = music.own
      if (own != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Choice(MemoryIcons.Music, own.name, tr(S.recap_music_own), own.id, chosen == own, Modifier.weight(1f)) { music.choose(own) }
          QuietButton(tr(S.change), "recap-music-change", onClick = pick)
        }
      } else {
        val mood = if (music.hasFailed) tr(S.recap_music_failed) else tr(S.recap_music_own_mood)
        Line(Icons.Add, tr(S.recap_music_own), mood, false, Modifier.testTag("recap-music-add").clickable(role = Role.Button, onClick = pick))
      }
      Choice(MemoryIcons.NoMusic, tr(S.recap_music_none), tr(S.recap_music_none_mood), "none", !music.isPicked && chosen == null) { music.choose(null) }
    }
  }
}

@Composable
private fun Choice(icon: ImageVector, name: String, mood: String?, tag: String, isChosen: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) =
  Line(icon, name, mood, isChosen, modifier.testTag("recap-music:$tag").selectable(isChosen, role = Role.RadioButton, onClick = onClick))

@Composable
private fun Line(icon: ImageVector, name: String, mood: String?, isChosen: Boolean, modifier: Modifier) {
  val colors = MaterialTheme.colorScheme
  Row(modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    Icon(icon, null, Modifier.padding(end = 18.dp).size(24.dp), tint = if (isChosen) colors.primary else colors.onSurfaceVariant)
    Column(Modifier.weight(1f)) {
      Text(name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
      if (mood != null) Text(mood, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    }
    if (isChosen) Icon(Icons.Check, null, Modifier.padding(start = 12.dp).size(24.dp), tint = colors.primary)
  }
}

/** What it is called and what it is like. */
@Composable
private fun RecapTrack.words(): Pair<String, String?> = when (id) {
  "daylight" -> tr(S.recap_music_daylight) to tr(S.recap_music_daylight_mood)
  "neon" -> tr(S.recap_music_neon) to tr(S.recap_music_neon_mood)
  "sunday" -> tr(S.recap_music_sunday) to tr(S.recap_music_sunday_mood)
  "stars" -> tr(S.recap_music_stars) to tr(S.recap_music_stars_mood)
  "finish" -> tr(S.recap_music_finish) to tr(S.recap_music_finish_mood)
  else -> id to null
}
