package de.opennoodle.gallery.ui.music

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.Sheet
import de.opennoodle.gallery.ui.design.components.StatusIcons
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.launch

/** Which music plays under the recap, the memory or the film, or none. It plays while one chooses. [noneMood] says what none is like here. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecapMusicSheet(music: RecapMusic, noneMood: String = tr(S.recap_music_none_mood), onDismiss: () -> Unit) {
  val scope = rememberCoroutineScope()
  val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) scope.launch { music.add(uri) } }
  val pick = { open.launch(arrayOf("audio/*", "application/ogg")) }
  Sheet(tr(S.recap_music), onDismiss) {
    Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()).selectableGroup()) {
      music.suited?.let { Choice(Icons.Memories, tr(S.memory_music_picked), it.words().first, PICKED, music.isPicked, onClick = music::choosePicked) }
      val chosen = if (music.isPicked) null else music.chosen
      for ((set, tracks) in music.tracks.groupBy { it.set }) {
        if (set == null) Loops(tracks, chosen, music::choose) else Fold(set, tracks, chosen, music::choose)
      }
      val own = music.own
      if (own != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Choice(Icons.Music, own.name, tr(S.recap_music_own), own.id, chosen == own, Modifier.weight(1f)) { music.choose(own) }
          QuietButton(tr(S.change), "recap-music-change", onClick = pick)
        }
      } else {
        val mood = if (music.hasFailed) tr(S.recap_music_failed) else tr(S.recap_music_own_mood)
        Line(Icons.Add, tr(S.recap_music_own), mood, false, Modifier.testTag("recap-music-add").clickable(role = Role.Button, onClick = pick))
      }
      Choice(Icons.NoMusic, tr(S.recap_music_none), noneMood, "none", !music.isPicked && chosen == null) { music.choose(null) }
    }
  }
}

@Composable
private fun Loops(tracks: List<RecapTrack>, chosen: RecapSong?, choose: (RecapTrack) -> Unit) {
  for (track in tracks) {
    val (name, mood) = track.words()
    Choice(Icons.Music, name, mood, track.id, chosen == track) { choose(track) }
  }
}

/** The loops of a set, away until it is tapped. Closed, it names the one of them that is chosen, which it opens for at first. */
@Composable
private fun Fold(set: String, tracks: List<RecapTrack>, chosen: RecapSong?, choose: (RecapTrack) -> Unit) {
  val inside = tracks.firstOrNull { it == chosen }
  var isOpen by rememberSaveable(set) { mutableStateOf(inside != null) }
  val (name, mood) = setWords(set)
  val turn = Modifier.testTag("recap-music-$set").clickable(role = Role.Button) { isOpen = !isOpen }.semantics {
    if (isOpen) collapse { isOpen = false; true } else expand { isOpen = true; true }
  }
  val isHere = inside != null && !isOpen
  Line(if (isOpen) Icons.Up else StatusIcons.ExpandMore, name, if (isHere) inside.words().first else mood, isHere, turn)
  if (isOpen) Column(Modifier.padding(start = 24.dp)) { Loops(tracks, chosen, choose) }
}

@Composable
private fun setWords(set: String): Pair<String, String?> = when (set) {
  "holidays" -> tr(S.recap_music_holidays) to tr(S.recap_music_holidays_mood)
  "seasons" -> tr(S.recap_music_seasons) to tr(S.recap_music_seasons_mood)
  else -> set to null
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
fun RecapTrack.words(): Pair<String, String?> = when (id) {
  "daylight" -> tr(S.recap_music_daylight) to tr(S.recap_music_daylight_mood)
  "neon" -> tr(S.recap_music_neon) to tr(S.recap_music_neon_mood)
  "sunday" -> tr(S.recap_music_sunday) to tr(S.recap_music_sunday_mood)
  "stars" -> tr(S.recap_music_stars) to tr(S.recap_music_stars_mood)
  "finish" -> tr(S.recap_music_finish) to tr(S.recap_music_finish_mood)
  "sleigh" -> tr(S.recap_music_sleigh) to tr(S.recap_music_sleigh_mood)
  "candle" -> tr(S.recap_music_candle) to tr(S.recap_music_candle_mood)
  "midnight" -> tr(S.recap_music_midnight) to tr(S.recap_music_midnight_mood)
  "moon" -> tr(S.recap_music_moon) to tr(S.recap_music_moon_mood)
  "letter" -> tr(S.recap_music_letter) to tr(S.recap_music_letter_mood)
  "parade" -> tr(S.recap_music_parade) to tr(S.recap_music_parade_mood)
  "waves" -> tr(S.recap_music_waves) to tr(S.recap_music_waves_mood)
  "spring" -> tr(S.recap_music_spring) to tr(S.recap_music_spring_mood)
  "summer" -> tr(S.recap_music_summer) to tr(S.recap_music_summer_mood)
  "fall" -> tr(S.recap_music_fall) to tr(S.recap_music_fall_mood)
  "frost" -> tr(S.recap_music_frost) to tr(S.recap_music_frost_mood)
  else -> id to null
}
