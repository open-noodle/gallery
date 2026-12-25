package de.opennoodle.gallery.ui.editing

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MOST_AT_ONCE = 20

/** The pictures someone uploaded to use as stickers, with a button for more, as a part of the sticker sheet's grid. */
@Stable
internal class OwnStickerSection(private val own: OwnStickers, private val scope: CoroutineScope, private val drawing: CoroutineDispatcher) {
  /** Puts one on the photo. */
  var onPick: (String) -> Unit = {}
  var pickPhotos: () -> Unit = {}
  private var isUploading by mutableStateOf(false)
  private var isEditing by mutableStateOf(false)
  private var problem by mutableStateOf<StringKey?>(null)

  val isShown: Boolean get() = own.isKnown
  private val note: StringKey? get() = problem ?: if (own.ids.isEmpty()) S.editor_sticker_yours_hint else null

  /** How many items it has in the grid. */
  val count: Int get() = 2 + own.ids.size + if (note == null) 0 else 1

  fun LazyGridScope.show() {
    item("own-title", { GridItemSpan(maxLineSpan) }, "own-title") { Title() }
    item("own-upload", contentType = "own-upload") { Upload() }
    itemsIndexed(own.ids, { _, id -> "own $id" }, contentType = { _, _ -> "own" }) { index, id -> Sticker(id, tr(S.editor_sticker_own_number, "number" to index + 1)) }
    note?.let { note ->
      item("own-note", { GridItemSpan(maxLineSpan) }, "own-note") {
        val colors = MaterialTheme.colorScheme
        Text(tr(note), Modifier.testTag("own-sticker-note"), color = if (problem == null) colors.onSurfaceVariant else colors.error, style = MaterialTheme.typography.bodySmall)
      }
    }
  }

  @Composable
  private fun Title() = Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(tr(S.editor_sticker_yours), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleSmall)
    if (own.ids.isNotEmpty()) {
      SecondButton(tr(if (isEditing) S.done else S.edit), { isEditing = !isEditing }, Modifier.testTag("own-stickers-edit"), fill = false, small = true)
    }
  }

  @Composable
  private fun Upload() {
    val label = tr(S.editor_sticker_upload)
    val shape = MaterialTheme.shapes.medium
    Box(
      Modifier.padding(2.dp).height(52.dp).fillMaxWidth().clip(shape).border(1.dp, MaterialTheme.colorScheme.outline, shape).testTag("own-sticker-upload")
        .clickable(!isUploading, role = Role.Button) { pickPhotos() }.semantics { contentDescription = label },
      Alignment.Center,
    ) { if (isUploading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Icon(Icons.Add, null) }
  }

  @Composable
  private fun Sticker(id: String, name: String) {
    val label = if (isEditing) "${tr(S.delete)}: $name" else name
    LaunchedEffect(id) { own.loadSmall(id, drawing) }
    Box(
      Modifier.padding(2.dp).height(52.dp).fillMaxWidth().clip(MaterialTheme.shapes.medium).testTag("own-sticker-$id")
        .clickable(role = Role.Button) { if (isEditing) remove(id) else put(id) }.semantics { contentDescription = label },
      Alignment.Center,
    ) {
      own.small[id]?.let { Image(it, null, Modifier.fillMaxSize().padding(2.dp), contentScale = ContentScale.Fit) }
      if (isEditing) Icon(Icons.Close, null, Modifier.align(Alignment.TopEnd).size(20.dp), tint = MaterialTheme.colorScheme.error)
    }
  }

  private fun attempt(otherwise: StringKey, work: suspend () -> Unit) {
    problem = null
    scope.launch {
      try {
        work()
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        problem = otherwise
      }
    }
  }

  /** [read] gives the file of a picked photo. A single one is put on the photo at once. */
  fun <T> upload(files: List<T>, read: suspend (T) -> ByteArray?) {
    if (files.isEmpty()) return
    isUploading = true
    attempt(S.editor_sticker_upload_failed) {
      try {
        for (file in files.take(MOST_AT_ONCE)) {
          val id = own.upload(read(file) ?: throw OwnStickers.NoPicture(), drawing)
          if (files.size == 1) onPick(id)
        }
      } finally {
        isUploading = false
      }
    }
  }

  private fun put(id: String) = attempt(S.errors_something_went_wrong) {
    own.prepare(id, drawing)
    onPick(id)
  }

  private fun remove(id: String) = attempt(S.errors_something_went_wrong) {
    own.remove(id)
    if (own.ids.isEmpty()) isEditing = false
  }
}

@Composable
internal fun rememberOwnStickerSection(own: OwnStickers, onPick: (String) -> Unit): OwnStickerSection {
  val scope = rememberCoroutineScope()
  val drawing = LocalDrawing.current
  val resolver = LocalContext.current.contentResolver
  val section = remember(own) { OwnStickerSection(own, scope, drawing) }
  val picked by rememberUpdatedState(onPick)
  val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MOST_AT_ONCE)) { photos: List<Uri> ->
    section.upload(photos) { photo -> withContext(Dispatchers.IO) { resolver.openInputStream(photo)?.use { it.readBytes() } } }
  }
  section.onPick = { picked(it) }
  section.pickPhotos = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
  LaunchedEffect(own) { own.load() }
  return section
}
