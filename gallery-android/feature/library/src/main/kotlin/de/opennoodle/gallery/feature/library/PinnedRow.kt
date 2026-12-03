package de.opennoodle.gallery.feature.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics

/** What the pinned row shows of a page: its name, and its newest photo or, without one, [icon]. */
class PinFace(val label: String, val photo: AssetDetails?, val icon: ImageVector? = null)

/** A slice's pages in the pinned row. */
interface PinFaces {
  /** Null for a page that is not this slice's, or is gone: the pin stays and is not shown. */
  @Composable
  fun face(route: Route): PinFace?

  /** What of this slice's may be pinned, by name. */
  @Composable
  fun candidates(): List<Pair<Route, String>>
}

/** Library's own: its lists, the phone's albums and partners. */
internal class OwnPins(private val model: LibraryModel) : PinFaces {
  @Composable
  override fun face(route: Route): PinFace? {
    val facts by model.facts.collectAsStateWithLifecycle()
    return when (route) {
      is Route.Photos -> if (!route.list.isOffered(facts.capabilities)) null else {
        val summary by model.summary(route.list).collectAsStateWithLifecycle()
        PinFace(tr(route.list.title), summary?.cover, route.list.icon)
      }
      is Route.DeviceAlbum -> {
        val albums by model.deviceAlbums.collectAsStateWithLifecycle()
        val album = albums?.firstOrNull { it.id.volume == route.volume && it.id.bucketId == route.bucketId } ?: return null
        val summary by model.summary(TimelineScope.DeviceAlbum(route.volume, route.bucketId)).collectAsStateWithLifecycle()
        PinFace(album.name ?: tr(S.on_this_device), summary?.cover, LibraryIcons.Phone)
      }
      is Route.Partner -> {
        val partners by model.partners.collectAsStateWithLifecycle()
        val partner = partners?.sharedBy?.firstOrNull { it.user.id == route.user } ?: return null
        val summary by model.summary(TimelineScope.Partner(route.user)).collectAsStateWithLifecycle()
        PinFace(partner.user.name, summary?.cover)
      }
      else -> null
    }
  }

  @Composable
  override fun candidates(): List<Pair<Route, String>> {
    val facts by model.facts.collectAsStateWithLifecycle()
    val albums by model.deviceAlbums.collectAsStateWithLifecycle()
    val partners by model.partners.collectAsStateWithLifecycle()
    val lists = PhotoList.entries.filter { it.isOffered(facts.capabilities) }.map { Route.Photos(it) to tr(it.title) }
    val device = albums.orEmpty().map { Route.DeviceAlbum(it.id.volume, it.id.bucketId) to (it.name ?: tr(S.on_this_device)) }
    val people = partners?.sharedBy.orEmpty().map { Route.Partner(it.user.id) to tr(S.partner_list_user_photos, "user" to it.user.name) }
    return lists + people + device
  }
}

/**
 * The pinned row (5.3, C): what the user chose, and a place to pin more. A long press, or TalkBack's actions, move a pin or take it
 * away. A pin whose page is gone is not shown and keeps its place.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PinnedRow(model: LibraryModel, pictures: LibraryPictures, others: List<PinFaces>, open: (Route) -> Unit, wide: Boolean) {
  val own = remember(model) { OwnPins(model) }
  val sources = remember(own, others) { listOf(own) + others }
  val pins by model.pins.collectAsStateWithLifecycle()
  val haptics = LocalHaptics.current
  var editing by rememberSaveable { mutableStateOf<String?>(null) }
  var adding by rememberSaveable { mutableStateOf(false) }

  val faces = pins.mapNotNull { route -> key(route) { sources.firstNotNullOfOrNull { it.face(route) } }?.let { route to it } }
  val candidates = sources.flatMap { it.candidates() }.filter { it.first !in pins }
  val canAdd = candidates.isNotEmpty() && pins.size < Pins.MOST
  if (faces.isEmpty() && !canAdd) return

  // Moves count among the pins that are shown; the others keep their places around them.
  fun move(route: Route, toward: Int) {
    val at = faces.indexOfFirst { it.first == route }
    val neighbor = faces.getOrNull(at + toward)?.first ?: return
    model.move(route, pins.indexOf(neighbor) - pins.indexOf(route))
    haptics.play(Haptic.Tick)
  }
  fun unpin(route: Route) {
    model.unpin(route)
    haptics.play(Haptic.Tick)
  }

  val width = if (wide) 128.dp else 104.dp
  val height = if (wide) 156.dp else 128.dp
  ShelfTitle(tr(S.library_pinned))
  LazyRow(Modifier.testTag("pinned"), contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    items(faces, { it.first.toString() }) { (route, face) ->
      val index = faces.indexOfFirst { it.first == route }
      PinCard(
        route, face, pictures, width, height,
        onOpen = { open(route) },
        onEdit = { editing = Pins.write(listOf(route)).single() },
        actions = buildList {
          if (index > 0) add(CustomAccessibilityAction(tr(S.library_move_earlier)) { move(route, -1); true })
          if (index < faces.lastIndex) add(CustomAccessibilityAction(tr(S.library_move_later)) { move(route, 1); true })
          add(CustomAccessibilityAction(tr(S.library_unpin)) { unpin(route); true })
        },
      )
    }
    if (canAdd) item("add") { AddPin(width, height) { adding = true } }
  }

  val edited = editing?.let { text -> Pins.read(listOf(text)).firstOrNull()?.takeIf { it in pins } }
  val editedFace = faces.firstOrNull { it.first == edited }
  // Unpinned meanwhile, here or elsewhere. One whose page is still being read waits for it.
  if (editing != null && edited == null) editing = null
  if (editedFace != null) {
    val (route, face) = editedFace
    val index = faces.indexOf(editedFace)
    ModalBottomSheet({ editing = null }, Modifier.testTag("pin-sheet").semantics { testTagsAsResourceId = true }) {
      Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
        Text(face.label, Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (index > 0) SheetRow(LibraryIcons.Earlier, tr(S.library_move_earlier), "pin-earlier") { move(route, -1) }
        if (index < faces.lastIndex) SheetRow(LibraryIcons.Later, tr(S.library_move_later), "pin-later") { move(route, 1) }
        SheetRow(LibraryIcons.Pin, tr(S.library_unpin), "unpin") {
          editing = null
          unpin(route)
        }
      }
    }
  }
  if (adding && canAdd) {
    ModalBottomSheet({ adding = false }, Modifier.testTag("add-pin-sheet").semantics { testTagsAsResourceId = true }) {
      Column(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
        Text(tr(S.library_pin_something), Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleMedium)
        for ((route, label) in candidates) {
          SheetRow(LibraryIcons.Add, label, "candidate:$route") {
            adding = false
            model.pin(route)
            haptics.play(Haptic.Tick)
          }
        }
      }
    }
  } else if (adding) {
    adding = false
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PinCard(
  route: Route,
  face: PinFace,
  pictures: LibraryPictures,
  width: androidx.compose.ui.unit.Dp,
  height: androidx.compose.ui.unit.Dp,
  onOpen: () -> Unit,
  onEdit: () -> Unit,
  actions: List<CustomAccessibilityAction>,
) {
  val source = remember { MutableInteractionSource() }
  val editLabel = tr(S.edit)
  Column(
    Modifier.width(width).testTag("pin:$route").clearAndSetSemantics {
      contentDescription = face.label
      role = Role.Button
      onClick { onOpen(); true }
      onLongClick(editLabel) { onEdit(); true }
      customActions = actions
    },
  ) {
    Box(
      Modifier.size(width, height).pressed(source, Press.Card).focusRing(source, RoundedCornerShape(24.dp)).clip(RoundedCornerShape(24.dp))
        .combinedClickable(source, ripple(), onLongClick = onEdit, onClick = onOpen),
      Alignment.Center,
    ) {
      Cover(face.photo, pictures, Modifier.fillMaxSize())
      if (face.photo == null && face.icon != null) Icon(face.icon, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Text(
      face.label, Modifier.padding(start = 4.dp, top = 7.dp), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
      maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
  }
}

@Composable
private fun AddPin(width: androidx.compose.ui.unit.Dp, height: androidx.compose.ui.unit.Dp, onAdd: () -> Unit) {
  val outline = MaterialTheme.colorScheme.outline
  val label = tr(S.library_pin_something)
  val source = remember { MutableInteractionSource() }
  Box(
    Modifier.size(width, height).testTag("add-pin").pressed(source, Press.Card).focusRing(source, RoundedCornerShape(24.dp)).clip(RoundedCornerShape(24.dp))
      .clickable(source, ripple(), role = Role.Button, onClick = onAdd).clearAndSetSemantics {
        contentDescription = label
        role = Role.Button
        onClick { onAdd(); true }
      },
    Alignment.Center,
  ) {
    Canvas(Modifier.fillMaxSize()) {
      val w = 1.5.dp.toPx()
      drawRoundRect(
        outline, Offset(w, w), Size(size.width - 2 * w, size.height - 2 * w), CornerRadius(23.dp.toPx()),
        style = Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx()))), alpha = .7f,
      )
    }
    Icon(LibraryIcons.Add, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

@Composable
private fun SheetRow(icon: ImageVector, label: String, tag: String, onClick: () -> Unit) {
  Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(tag).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 24.dp, vertical = 12.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
  ) {
    Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
  }
}
