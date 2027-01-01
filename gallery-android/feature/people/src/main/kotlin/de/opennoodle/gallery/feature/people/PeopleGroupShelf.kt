package de.opennoodle.gallery.feature.people

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.PeopleGroup
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.launch

@Composable
internal fun PeopleHeading(text: String) {
  Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
}

@Composable
internal fun PeopleGroupShelf(model: PeopleGroupsModel, state: PeopleState) {
  val groups = model.items.orEmpty()
  val unnamed = tr(S.no_name)
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
    PeopleHeading(tr(S.people_collections))
    BoxWithConstraints(Modifier.fillMaxWidth()) {
      val width = minOf(440.dp, if (groups.size == 1) maxWidth else maxWidth * .92f)
      LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(groups, key = { it.personIds.joinToString(",") }) { group ->
          GroupCard(model, group, state.rules.isOnline, width) { model.open(group, state.list.people, unnamed) }
        }
      }
    }
  }
}

@Composable
private fun GroupCard(model: PeopleGroupsModel, group: PeopleGroup, online: Boolean, width: Dp, onOpen: () -> Unit) {
  val name = ServerText.line(group.name)
  val side = with(LocalDensity.current) { width.roundToPx() }
  var confirming by rememberSaveable { mutableStateOf(false) }
  val cover by produceState<ImageBitmap?>(null, model, group, online) {
    if (online) {
      try {
        value = model.cover(group, side)
      } catch (e: AppException) {
        android.util.Log.w("PeopleGroups", "Cannot load cover: ${e.error.javaClass.simpleName}")
        value = null
      }
    }
  }
  Box(
    Modifier.width(width).aspectRatio(4f / 3).clip(RoundedCornerShape(22.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)
      .combinedClickable(
        role = Role.Button, onClick = onOpen, onLongClickLabel = tr(S.people_collection_remove),
        onLongClick = if (online) ({ confirming = true }) else null,
      ),
  ) {
    val picture = cover
    if (picture == null) Icon(Icons.PhotosOutline, null, Modifier.align(Alignment.Center).size(48.dp), MaterialTheme.colorScheme.onSurfaceVariant)
    else Image(picture, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(.35f to Color.Transparent, 1f to Color.Black.copy(alpha = .8f))))
    Text(
      name, Modifier.align(Alignment.BottomStart).padding(14.dp), color = Color.White, style = MaterialTheme.typography.titleMedium,
      fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
    )
  }
  if (confirming) {
    val scope = rememberCoroutineScope()
    val saving = rememberSaving { confirming = false }
    val prompt = tr(S.people_collection_remove_prompt, "name" to name)
    Confirm(
      tr(S.people_collection_remove), saving.error?.let { failure(it, S.errors_cant_apply_changes) } ?: prompt, tr(S.delete),
      { scope.launch { saving.run { model.change(group, remove = true) } } }, { if (!saving.isBusy) confirming = false }, danger = true,
    )
  }
}
