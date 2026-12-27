package de.opennoodle.gallery.feature.people

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.PersonFace
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.Sheet
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import kotlinx.coroutines.launch
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Their faces, as the web's picker shows them: the one that is tapped becomes their picture. Stays open, with the reason, when the
 * server refuses.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PictureSheet(person: PersonRef, pictures: FacePictures, actions: PersonActions, onClose: () -> Unit) {
  var faces by remember { mutableStateOf<List<PersonFace>>(emptyList()) }
  // Null once there are no more.
  var next by remember { mutableStateOf<Int?>(1) }
  var readError by remember { mutableStateOf<AppError?>(null) }
  var attempt by remember { mutableIntStateOf(0) }
  var busy by remember { mutableStateOf<RemoteId?>(null) }
  var error by remember { mutableStateOf<AppError?>(null) }
  val scope = rememberCoroutineScope()
  val haptics = LocalHaptics.current
  fun choose(face: PersonFace) {
    if (busy != null) return
    if (face.isPicture) return onClose()
    busy = face.id
    error = null
    scope.launch {
      error = actions.picture(person, face.id)
      busy = null
      haptics.play(if (error == null) Haptic.Confirm else Haptic.Reject)
      if (error == null) onClose()
    }
  }
  Sheet(tr(S.select_featured_photo), onClose, state = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    error?.let { Problem(failure(it, S.errors_unable_to_set_feature_photo)) }
    LazyVerticalGrid(
      GridCells.Adaptive(80.dp), Modifier.weight(1f, fill = false).fillMaxWidth().heightIn(min = 160.dp).testTag("person-faces"),
      verticalArrangement = Arrangement.spacedBy(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      items(faces, { "${it.id}" }) { face -> FaceTile(person, face, pictures, busy) { choose(face) } }
      val page = next
      // Without a key: with one the grid stays at this row when the first faces come in above it.
      if (page != null || faces.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
        Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), Alignment.Center) {
          when {
            page == null -> Text(tr(S.no_faces_found), Modifier.testTag("person-faces-none"), color = MaterialTheme.colorScheme.onSurfaceVariant)
            readError != null -> androidx.compose.foundation.layout.Column {
              Problem(failure(readError!!, S.errors_unable_to_load_faces))
              QuietButton(tr(S.retry), "retry", Modifier.fillMaxWidth()) { attempt++ }
            }
            else -> CircularProgressIndicator()
          }
          // Another page once its end is reached.
          if (page != null) LaunchedEffect(page, attempt) {
            readError = null
            val read = actions.faces(person, page)
            readError = read.error
            if (read.error == null) {
              val known = faces.mapTo(HashSet()) { it.id }
              val new = read.faces.filter { known.add(it.id) }
              faces = faces + new
              next = if (read.hasMore && new.isNotEmpty()) page + 1 else null
            }
          }
        }
      }
    }
  }
}

@Composable
private fun FaceTile(person: PersonRef, face: PersonFace, pictures: FacePictures, busy: RemoteId?, onClick: () -> Unit) {
  val side = with(LocalDensity.current) { 96.dp.roundToPx() }
  val picture by produceState<ImageBitmap?>(null, person, face.id, side) { value = pictures.crop(person, face.id, side) }
  val colors = MaterialTheme.colorScheme
  val locale = LocalStrings.current.locale.locale
  val label = face.takenOn?.let { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(it) } ?: tr(S.image)
  Box(Modifier.aspectRatio(1f).testTag("person-face:${face.id}")) {
    Box(
      Modifier.fillMaxSize().clip(CircleShape).background(colors.surfaceContainerHigh)
        .selectable(face.isPicture, enabled = busy == null, role = Role.RadioButton, onClick = onClick).semantics { contentDescription = label },
      Alignment.Center,
    ) {
      picture?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
      if (busy == face.id) Box(Modifier.fillMaxSize().background(colors.scrim.copy(alpha = .4f)), Alignment.Center) { CircularProgressIndicator(Modifier.size(28.dp), colors.surface) }
    }
    if (face.isPicture) Icon(
      Icons.Check, null, Modifier.align(Alignment.BottomEnd).size(24.dp).background(colors.primary, CircleShape).padding(4.dp), tint = colors.onPrimary,
    )
  }
}
