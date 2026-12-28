package de.opennoodle.gallery.feature.editor

import android.text.format.DateFormat
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.rest.editor.LensId
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.editing.LabelledSlider
import de.opennoodle.gallery.ui.editing.LensSample
import de.opennoodle.gallery.ui.editing.LocalDrawing
import de.opennoodle.gallery.ui.editing.PictureTile
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/** The lenses, each shown on the face it goes on (`LensControls.swift`). */
@Composable
internal fun LensPanel(open: OpenEdit, takenHere: LocalTime?, enabled: Boolean) {
  val desk = open.desk
  val lenses = desk.draft.lenses
  val lens = lenses.firstOrNull()
  val haptics = LocalHaptics.current
  val time = clock(takenHere)
  val text = lens?.text ?: open.lensText ?: time
  val latest by rememberUpdatedState(text)
  LaunchedEffect(open) { open.findFaces { latest } }

  Column(Modifier.fillMaxWidth().padding(top = 4.dp), Arrangement.spacedBy(8.dp)) {
    val pictures = pictures(open, lens?.points ?: open.faces.firstOrNull(), text)
    Row(
      Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp).selectableGroup(), Arrangement.spacedBy(8.dp),
    ) {
      for (pair in CHOICES) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          for (each in pair) {
            val isWaiting = each != null && open.waitingLens == each
            Box(contentAlignment = Alignment.TopCenter) {
              PictureTile(
                tr(each.title), pictures[each], if (open.waitingLens == null) lens?.lens == each else isWaiting, enabled, "lens-${each?.name ?: "None"}",
              ) {
                open.wear(each, text)
                haptics.play(Haptic.Tick)
              }
              if (isWaiting) CircularProgressIndicator(Modifier.padding(top = 24.dp).size(24.dp), OnPhoto.content, 2.dp)
            }
          }
        }
      }
    }
    val hint = when {
      open.lensFaces == LensFaces.Looking -> S.editor_lens_looking
      lens != null -> S.editor_lens_move
      open.lensFaces != LensFaces.None && open.faces.isEmpty() -> S.editor_lens_no_face
      else -> null
    }
    if (hint != null) {
      Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
      ) {
        if (open.lensFaces == LensFaces.Looking) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        Text(tr(hint), Modifier.testTag("lens-hint"), color = OnPhoto.content.copy(alpha = .7f), style = MaterialTheme.typography.bodySmall)
      }
    }
    if (lens?.lens?.lens?.hasText == true) {
      val focus = LocalFocusManager.current
      OutlinedTextField(
        text,
        { to ->
          open.lensText = to
          desk.change { it.setLensText(to) }
        },
        Modifier.fillMaxWidth().padding(horizontal = 20.dp).testTag("lens-text"), enabled, label = { Text(tr(S.editor_markup_text)) }, singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = {
          desk.finish()
          focus.clearFocus()
        }),
      )
    }
    if (lens != null) {
      val percent = NumberFormat.getPercentInstance(LocalStrings.current.locale.locale).format(lens.opacity / 100)
      LabelledSlider(
        tr(S.editor_strength), percent, lens.opacity.coerceIn(10.0, 100.0), 10.0..100.0, enabled, "lens-strength",
        { to -> desk.change { it.setLensStrength(to.roundToInt().toDouble(), isDone = false) } },
        { desk.change { draft -> draft.setLensStrength(draft.lenses.firstOrNull()?.opacity ?: 100.0) } }, null, Modifier.padding(horizontal = 20.dp),
      )
    }
  }
}

/** A face with each lens, null as it is; empty until they are drawn. */
@Composable
private fun pictures(open: OpenEdit, eyes: List<Double>?, text: String): Map<LensId?, ImageBitmap> {
  val photo = open.samples?.photo
  val drawing = LocalDrawing.current
  val side = with(LocalDensity.current) { 68.dp.roundToPx() }
  var made by remember(photo) { mutableStateOf(emptyMap<LensId?, ImageBitmap>()) }
  LaunchedEffect(photo, eyes, text, side) {
    if (photo == null) return@LaunchedEffect
    // A finger that pulls at an eye would draw all of them all the time.
    if (made.isNotEmpty()) delay(REST_MS)
    made = withContext(drawing) {
      val face = LensSample(photo, eyes, side)
      (listOf(null) + LensId.entries).associateWith {
        ensureActive()
        face.with(it, text).asImageBitmap()
      }
    }
  }
  return made
}

/** When a photo was taken, as the clock of this phone says it. */
@Composable
private fun clock(time: LocalTime?): String {
  if (time == null) return ""
  val locale = LocalStrings.current.locale.locale
  val is24 = DateFormat.is24HourFormat(LocalContext.current)
  return remember(time, locale, is24) { DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, if (is24) "Hm" else "hm"), locale).format(time) }
}

private val CHOICES: List<List<LensId?>> = (listOf(null) + LensId.entries).chunked(2)
private const val REST_MS = 200L

private val LensId?.title: StringKey
  get() = when (this) {
    null -> S.none
    LensId.Freckles -> S.editor_lens_freckles
    LensId.Blinds -> S.editor_lens_blinds
    LensId.SoftHeart -> S.editor_lens_soft_heart
    LensId.Smileys -> S.editor_lens_smileys
    LensId.HeartHalo -> S.editor_lens_heart_halo
    LensId.Retro -> S.editor_lens_retro
    LensId.Time -> S.editor_lens_time
    LensId.Grin -> S.editor_lens_grin
    LensId.Cat -> S.editor_lens_cat
    LensId.Bunny -> S.editor_lens_bunny
    LensId.FlowerCrown -> S.editor_lens_flower_crown
    LensId.HeartEyes -> S.editor_lens_heart_eyes
    LensId.Shades -> S.editor_lens_shades
    LensId.Moustache -> S.editor_lens_moustache
    LensId.Party -> S.editor_lens_party
    LensId.Crown -> S.editor_lens_crown
    LensId.Santa -> S.editor_lens_santa
    LensId.Reindeer -> S.editor_lens_reindeer
    LensId.Astronaut -> S.editor_lens_astronaut
    LensId.BigEyes -> S.editor_lens_big_eyes
    LensId.TinyFace -> S.editor_lens_tiny_face
    LensId.BigMouth -> S.editor_lens_big_mouth
  }
