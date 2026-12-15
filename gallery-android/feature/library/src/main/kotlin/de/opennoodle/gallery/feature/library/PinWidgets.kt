package de.opennoodle.gallery.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.grid.WidgetSize
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Where a photo of a mosaic opens: the viewer over the Collections page, among the photos of [scope], on [row]. */
typealias OpenPinPhoto = (scope: TimelineScope, row: RowKey) -> Unit

private val NOTHING: StateFlow<PinPhotos?> = MutableStateFlow(null)
private val NO_SUMMARY: StateFlow<ListSummary?> = MutableStateFlow(null)

/**
 * A pin with a widget of its own on the Collections page (#1425; iOS `PinWidget`), filling its cell at any of its five sizes
 * ([PinContent]). A tile, strip or small pin is its cover with its name (and count, but on a tile) over it, and opens its page. A medium
 * or large one is a mosaic of its page's first photos with its name and count over them: a photo opens the viewer over the Collections
 * page ([onPhoto]), on that photo, among the pinned page's photos; the name opens the page. Its photos are read while it is seen, from
 * where its page reads them; until then, without any, and without the server, it is its cover.
 */
@Composable
internal fun PinWidget(
  route: Route?, face: PinFace?, model: LibraryModel, pictures: LibraryPictures, size: WidgetSize, onOpen: () -> Unit, onPhoto: OpenPinPhoto?,
) {
  if (face == null || route == null) return
  val scope = Pins.scopeOf(route)
  val facts by model.facts.collectAsStateWithLifecycle()
  val mosaic = PinContent.most(size) > 0 && scope != null
  val photos by (if (mosaic) model.pinPhotos(scope) else NOTHING).collectAsStateWithLifecycle()
  // The count of a cover: what the page's index says, as the quick tiles read it.
  val summary by (if (scope != null && !mosaic && PinContent.showsCount(size)) model.summary(scope) else NO_SUMMARY).collectAsStateWithLifecycle()
  val count = if (!PinContent.showsCount(size)) null else photos?.count ?: summary?.count
  val read = photos
  val id = Pins.write(listOf(route)).single()
  Box(Modifier.fillMaxSize().clip(MaterialTheme.shapes.medium).testTag("pin-widget:$id")) {
    when (val content = PinContent.of(size, read?.photos?.size, isOffline = !facts.isOnline)) {
      PinContent.Cover -> PinCover(face, pictures, size, count, onOpen)
      is PinContent.Mosaic -> PinMosaic(face, pictures, size, count, read!!, content.shown, onOpen, onPhoto)
    }
  }
}

@Composable
private fun PinCover(face: PinFace, pictures: LibraryPictures, size: WidgetSize, count: Int?, onOpen: () -> Unit) {
  val items = count?.let { tr(S.items_count, "count" to it) }
  Box(
    Modifier.fillMaxSize().clickable(onClickLabel = face.label, onClick = onOpen).testTag("pin-cover").clearAndSetSemantics {
      contentDescription = face.label
      role = Role.Button
      if (items != null) stateDescription = items
      onClick { onOpen(); true }
    },
  ) {
    Cover(face.photo, pictures, Modifier.fillMaxSize())
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(.45f to Color.Transparent, 1f to OnPhoto.scrim)))
    val small = size == WidgetSize.Tile || size == WidgetSize.Strip
    Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 10.dp, vertical = if (size == WidgetSize.Tile) 8.dp else 12.dp)) {
      Text(
        face.label, color = OnPhoto.content, style = if (size == WidgetSize.Tile) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold, maxLines = if (size == WidgetSize.Tile || size == WidgetSize.Small) 2 else 1, overflow = TextOverflow.Ellipsis,
      )
      if (count != null) {
        Text(
          java.text.NumberFormat.getIntegerInstance(de.opennoodle.gallery.ui.design.strings.LocalStrings.current.locale.locale).format(count), Modifier.testTag("pin-count"), color = OnPhoto.content.copy(alpha = .85f),
          style = if (small) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, maxLines = 1,
        )
      }
    }
  }
}

/** Medium: the first photo large in the first half, the others sharing the second two by two; large: up to three by three. */
@Composable
private fun PinMosaic(
  face: PinFace, pictures: LibraryPictures, size: WidgetSize, count: Int?, photos: PinPhotos, shown: Int, onOpen: () -> Unit, onPhoto: OpenPinPhoto?,
) {
  val total = photos.count
  @Composable
  fun Photo(i: Int, modifier: Modifier) {
    val label = tr(S.memories_photo_of, "index" to i + 1, "count" to total)
    val open = { if (onPhoto != null) onPhoto(photos.scope, photos.rows[i]) else onOpen() }
    Cover(
      photos.photos.getOrNull(i), pictures,
      modifier.clickable(onClick = open).testTag("pin-photo-$i").clearAndSetSemantics {
        contentDescription = label
        role = Role.Button
        onClick { open(); true }
      },
    )
  }
  Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainer)) {
    if (size == WidgetSize.Large) {
      FittedRows(shown, TileShape(3, 3, 1.0, true), MOSAIC_GAP) { i, m -> Photo(i, m) }
    } else {
      val beside = PinContent.mediumBeside(shown)
      Row(Modifier.fillMaxSize(), Arrangement.spacedBy(MOSAIC_GAP)) {
        Photo(0, Modifier.weight(1f).fillMaxHeight())
        if (beside > 0) Box(Modifier.weight(1f).fillMaxHeight()) { FittedRows(beside, TileShape(2, 2, 1.0, true), MOSAIC_GAP) { i, m -> Photo(i + 1, m) } }
      }
    }
    // The name over the photos' lower half, which opens the page.
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(.5f to Color.Transparent, 1f to Color.Black.copy(alpha = .6f))))
    val items = count?.let { tr(S.items_count, "count" to it) }
    val all = tr(S.view_all)
    Row(
      Modifier.align(Alignment.BottomStart).clickable(onClickLabel = all, onClick = onOpen).padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 10.dp)
        .testTag("pin-name").clearAndSetSemantics {
          contentDescription = face.label
          if (items != null) stateDescription = items
          heading()
          role = Role.Button
          onClick(all) { onOpen(); true }
        },
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(face.label, Modifier.weight(1f, fill = false), color = OnPhoto.content, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
      if (count != null) {
        Text(
          java.text.NumberFormat.getIntegerInstance(de.opennoodle.gallery.ui.design.strings.LocalStrings.current.locale.locale).format(count), Modifier.padding(start = 6.dp), color = OnPhoto.content.copy(alpha = .85f), style = MaterialTheme.typography.bodySmall,
          fontWeight = FontWeight.Medium, maxLines = 1,
        )
      }
      Icon(Icons.Forward, null, Modifier.padding(start = 4.dp).size(16.dp), tint = OnPhoto.content)
    }
  }
}

/** Between a mosaic's photos. */
private val MOSAIC_GAP = 2.dp
