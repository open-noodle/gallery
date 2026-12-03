package de.opennoodle.gallery.feature.incoming

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.ThumbnailUtils
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import de.opennoodle.gallery.ui.design.components.FormPage
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.Notice
import de.opennoodle.gallery.ui.design.components.StatusIcons
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** What the page asks of the app. */
interface IncomingActions {
  fun upload()

  fun retry()

  fun choose(target: Target?)

  /** Done, or back: the page goes, and what is on its way goes on. */
  fun leave()
}

/**
 * Files another app shared, to upload (Flutter's `share_intent.page.dart`): each with its picture, size and what became of it, where
 * they go besides the timeline, and the one button. [targets]: the albums and spaces they may go into; null where none may be chosen.
 * [copyOf] is where a file's copy is, for its picture.
 */
@Composable
fun IncomingPage(state: IncomingState?, targets: List<Target>?, copyOf: (IncomingFile) -> File?, actions: IncomingActions, modifier: Modifier = Modifier) {
  val count = state?.uploadable ?: 0
  FormPage(modifier.testTag("incoming"), tr(S.upload_to_immich, "count" to count), actions::leave) {
    if (state == null) return@FormPage
    when (state.phase) {
      Phase.Preparing -> Preparing()
      Phase.Nothing -> Notice(tr(S.incoming_nothing))
      else -> Unit
    }
    if (state.batch.leftOut > 0) Notice(tr(S.incoming_left_out))
    if (state.phase != Phase.Preparing && state.phase != Phase.Nothing) {
      if (!state.online && state.phase != Phase.Over) Notice(tr(S.incoming_offline), warning = false)
      TargetRow(state, targets, actions)
    }
    for (row in state.rows) FileRow(row, copyOf(row.file))
    if (state.phase == Phase.Choosing || state.phase == Phase.Uploading) {
      Text(tr(S.incoming_phone_unchanged), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
    Buttons(state, actions)
  }
}

@Composable
private fun Preparing() {
  Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(tr(S.incoming_preparing), style = MaterialTheme.typography.bodyLarge)
    LinearProgressIndicator(Modifier.fillMaxWidth().testTag("preparing"))
  }
}

@Composable
private fun TargetRow(state: IncomingState, targets: List<Target>?, actions: IncomingActions) {
  val chosen = state.batch.target
  val canChoose = state.phase == Phase.Choosing && state.mayUpload
  var picking by rememberSaveable { mutableStateOf(false) }
  if (chosen != null) {
    Row(Modifier.fillMaxWidth().testTag("target"), verticalAlignment = Alignment.CenterVertically) {
      Icon(if (chosen.kind == Target.Kind.Space) Icons.Spaces else Icons.Albums, null, Modifier.padding(end = 12.dp))
      Text(tr(S.incoming_into, "name" to chosen.name), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
      if (canChoose) IconButton({ actions.choose(null) }, Modifier.testTag("target-clear")) { Icon(Icons.Close, tr(S.remove)) }
    }
  } else if (canChoose && !targets.isNullOrEmpty()) {
    OutlinedButton({ picking = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("choose-target")) { Text(tr(S.add_to_album_or_space)) }
  }
  if (picking && targets != null) TargetSheet(targets, { actions.choose(it); picking = false }) { picking = false }
}

@Composable
private fun FileRow(row: IncomingRow, copy: File?) {
  val file = row.file
  val status = statusOf(row)
  Row(
    Modifier.fillMaxWidth().heightIn(min = 64.dp).testTag("file-${file.index}").semantics(mergeDescendants = true) {
      contentDescription = listOfNotNull(file.name, status).joinToString(", ")
    },
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Thumbnail(file, copy)
    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
      Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
      val detail = file.problem?.let { problemText(it) } ?: file.size?.let(::sizeText)
      if (detail != null) {
        Text(detail, color = if (file.problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
      }
    }
    UploadMark(row.upload)
  }
}

@Composable
private fun statusOf(row: IncomingRow): String? = when (val upload = row.upload) {
  null, UploadState.Unknown -> null
  UploadState.Waiting -> tr(S.waiting)
  is UploadState.Running -> tr(S.uploading)
  UploadState.Uploaded -> tr(S.upload_status_uploaded)
  is UploadState.Failed -> listOfNotNull(tr(S.failed), upload.reason).joinToString(": ")
}

@Composable
private fun UploadMark(upload: UploadState?) {
  Box(Modifier.size(40.dp), Alignment.Center) {
    when (upload) {
      null, UploadState.Unknown -> Unit
      UploadState.Waiting -> Icon(StatusIcons.Hourglass, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
      is UploadState.Running ->
        if (upload.fraction == null) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
        else CircularProgressIndicator({ upload.fraction }, Modifier.size(24.dp), strokeWidth = 3.dp)
      UploadState.Uploaded -> Icon(StatusIcons.CloudDone, null, tint = MaterialTheme.colorScheme.primary)
      is UploadState.Failed -> Icon(StatusIcons.Failed, null, tint = MaterialTheme.colorScheme.error)
    }
  }
}

@Composable
private fun Thumbnail(file: IncomingFile, copy: File?) {
  val picture by produceState<ImageBitmap?>(null, copy, file.problem) {
    if (copy != null && file.problem == null) value = withContext(Dispatchers.IO) { thumbnailOf(copy, file.isVideo, 192) }
  }
  Box(Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh), Alignment.Center) {
    val shown = picture
    if (shown != null) Image(shown, null, Modifier.size(56.dp), contentScale = ContentScale.Crop)
    else Icon(if (file.isVideo) StatusIcons.Videocam else StatusIcons.PhotoLibrary, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

@Composable
private fun Buttons(state: IncomingState, actions: IncomingActions) {
  when (state.phase) {
    Phase.Preparing -> Unit
    Phase.Choosing -> MainButton(tr(S.upload), actions::upload, Modifier.testTag("upload"), enabled = state.mayUpload)
    Phase.Uploading -> MainButton(
      tr(S.shared_intent_upload_button_progress_text, "current" to state.uploaded, "total" to state.uploadable), {}, Modifier.testTag("uploading"), busy = true,
    )
    Phase.Over, Phase.Nothing -> {
      if (state.failed > 0 && state.mayUpload) OutlinedButton(actions::retry, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("retry")) { Text(tr(S.retry)) }
      MainButton(tr(S.done), actions::leave, Modifier.testTag("done"))
    }
  }
}

@Composable
private fun problemText(problem: Problem) = when (problem) {
  Problem.NotMedia -> tr(S.incoming_not_media)
  Problem.Unreadable -> tr(S.incoming_unreadable)
  Problem.TooLarge -> tr(S.incoming_too_large)
}

/** Bytes as the system says them elsewhere: 1 decimal, powers of 1024. */
internal fun sizeText(bytes: Long): String {
  val units = listOf("B", "KB", "MB", "GB", "TB")
  var value = bytes.toDouble()
  var unit = 0
  while (value >= 1024 && unit < units.lastIndex) {
    value /= 1024
    unit++
  }
  return if (unit == 0) "$bytes B" else "%.1f %s".format(value, units[unit])
}

/** A small picture of a copy. Null for what the system cannot decode. */
internal fun thumbnailOf(file: File, isVideo: Boolean, side: Int): ImageBitmap? = try {
  val bitmap: Bitmap = if (isVideo) ThumbnailUtils.createVideoThumbnail(file, Size(side, side), null)
  else ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
    val scale = maxOf(1, minOf(info.size.width, info.size.height) / side)
    decoder.setTargetSize(maxOf(1, info.size.width / scale), maxOf(1, info.size.height / scale))
    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
  }
  bitmap.asImageBitmap()
} catch (_: IOException) {
  null
} catch (_: RuntimeException) {
  null
}

/** The albums and spaces to choose from, spaces first. */
@Composable
private fun TargetSheet(targets: List<Target>, choose: (Target) -> Unit, dismiss: () -> Unit) {
  Dialog(dismiss) {
    // A dialog is a window of its own and does not inherit the names tests find things by.
    Surface(Modifier.semantics { testTagsAsResourceId = true }, shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
      Column(
        Modifier.padding(vertical = 16.dp).heightIn(max = 520.dp).verticalScroll(rememberScrollState())
          .testTag("targets"),
      ) {
        Text(tr(S.add_to_album_or_space), Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleLarge)
        for (target in targets.sortedBy { it.kind != Target.Kind.Space }) {
          Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button) { choose(target) }.padding(horizontal = 24.dp).testTag("target-${target.id}"),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(if (target.kind == Target.Kind.Space) Icons.Spaces else Icons.Albums, null, Modifier.padding(end = 16.dp))
            Text(target.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
          }
        }
      }
    }
  }
}
