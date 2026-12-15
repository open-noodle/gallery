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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.Route
import androidx.compose.material3.HorizontalDivider
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.style.TextAlign
import de.opennoodle.gallery.ui.design.components.ActionRow
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.GroupHeading
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.Sheet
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
 * The pinned row: what the user chose, and a place to pin more. A long press, or TalkBack's actions, move a pin or take it
 * away. A pin whose page is gone is not shown and keeps its place. [faces]: the pins it draws, those that can be shown and have no widget
 * of their own on the page (#1425); [allPlaced]: every pin has one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PinnedRow(
  model: LibraryModel, pictures: LibraryPictures, sources: List<PinFaces>, faces: List<Pair<Route, PinFace>>, allPlaced: Boolean,
  open: (Route) -> Unit, wide: Boolean, large: Boolean = false,
) {
  val pins by model.pins.collectAsStateWithLifecycle()
  val haptics = LocalHaptics.current
  var editing by rememberSaveable { mutableStateOf<String?>(null) }
  var adding by rememberSaveable { mutableStateOf(false) }

  val candidates = sources.flatMap { it.candidates() }.filter { it.first !in pins }
  val canAdd = candidates.isNotEmpty() && pins.size < Pins.MOST
  // Every pin has a widget of its own on the page: no row. Pins none of which can be shown keep it, with its "+".
  if (faces.isEmpty() && (!canAdd || allPlaced)) return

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

  // At medium size (#1425, iOS `isLarge`) the cards are twice the size.
  val twice = if (large) 2 else 1
  val width = (if (wide) 128.dp else 104.dp) * twice
  val height = (if (wide) 156.dp else 128.dp) * twice
  ShelfTitle(tr(S.library_pinned))
  LazyRow(Modifier.testTag("pinned"), contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    items(faces, { it.first.toString() }) { (route, face) ->
      val index = faces.indexOfFirst { it.first == route }
      PinCard(
        route, face, pictures, width, height, large,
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
    Sheet(face.label, { editing = null }, Modifier.testTag("pin-sheet")) {
      Group {
        if (index > 0) ActionRow(LibraryIcons.Earlier, tr(S.library_move_earlier), "pin-earlier") { move(route, -1) }
        if (index < faces.lastIndex) ActionRow(LibraryIcons.Later, tr(S.library_move_later), "pin-later") { move(route, 1) }
        // Unpinning takes it off the row: last, after a divider, in red.
        if (faces.size > 1) HorizontalDivider()
        ActionRow(LibraryIcons.Pin, tr(S.library_unpin), "unpin", danger = true) {
          editing = null
          unpin(route)
        }
      }
    }
  }
  if (adding && canAdd) {
    PinSheet(candidates, sources, pictures, { adding = false }) { route ->
      adding = false
      model.pin(route)
      haptics.play(Haptic.Tick)
    }
  } else if (adding) {
    adding = false
  }
}

/** What may be pinned, by name, in sections by kind, each with its cover, and a search over the names (the iOS app's `PinSheet`). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PinSheet(
  candidates: List<Pair<Route, String>>, sources: List<PinFaces>, pictures: LibraryPictures, onDismiss: () -> Unit, onPin: (Route) -> Unit,
) {
  var query by rememberSaveable { mutableStateOf("") }
  val sections = remember(candidates, query) { PinGroup.sections(candidates, query) }
  Sheet(tr(S.library_pin_something), onDismiss, Modifier.testTag("add-pin-sheet")) {
    OutlinedTextField(
      query, { query = it }, Modifier.fillMaxWidth().testTag("pin-query"), singleLine = true, placeholder = { Text(tr(S.search)) },
      leadingIcon = { Icon(Icons.Search, null) }, shape = CircleShape,
      trailingIcon = if (query.isEmpty()) null else ({ RoundButton(Icons.Close, tr(S.clear), "pin-clear") { query = "" } }),
    )
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
      if (sections.isEmpty()) Text(
        tr(S.no_results), Modifier.fillMaxWidth().padding(vertical = 24.dp).testTag("pin-none"), color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
      )
      for ((group, rows) in sections) {
        GroupHeading(groupTitle(group))
        Group {
          for ((route, label) in rows) {
            ActionRow(
              LibraryIcons.Pin, label, "candidate:$route", trailing = { Icon(LibraryIcons.Pin, null, tint = MaterialTheme.colorScheme.primary) },
              leading = { CandidateCover(route, sources, pictures) },
            ) { onPin(route) }
          }
        }
      }
    }
  }
}

/** Its newest photo where its page has one, else its icon. */
@Composable
private fun CandidateCover(route: Route, sources: List<PinFaces>, pictures: LibraryPictures) {
  val face = key(route) { sources.firstNotNullOfOrNull { it.face(route) } }
  Box(Modifier.size(36.dp).clip(MaterialTheme.shapes.small).testTag("candidate-cover:$route"), Alignment.Center) {
    Cover(face?.photo, pictures, Modifier.fillMaxSize())
    if (face?.photo == null) Icon(face?.icon ?: LibraryIcons.Pin, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

@Composable
private fun groupTitle(group: PinGroup) = when (group) {
  PinGroup.Pages -> tr(S.collections)
  PinGroup.Albums -> tr(S.albums)
  PinGroup.Spaces -> tr(S.spaces)
  PinGroup.People -> tr(S.people)
  PinGroup.Partners -> tr(S.partners)
  PinGroup.Device -> tr(S.on_this_device)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PinCard(
  route: Route,
  face: PinFace,
  pictures: LibraryPictures,
  width: androidx.compose.ui.unit.Dp,
  height: androidx.compose.ui.unit.Dp,
  large: Boolean,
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
      Modifier.size(width, height).pressed(source, Press.Card).focusRing(source, MaterialTheme.shapes.medium).clip(MaterialTheme.shapes.medium)
        .combinedClickable(source, ripple(), onLongClick = onEdit, onClick = onOpen),
      Alignment.Center,
    ) {
      Cover(face.photo, pictures, Modifier.fillMaxSize())
      if (face.photo == null && face.icon != null) Icon(face.icon, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Text(
      face.label, Modifier.padding(start = 4.dp, top = 7.dp), style = if (large) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
      fontWeight = FontWeight.SemiBold,
      maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
  }
}

@Composable
private fun AddPin(width: androidx.compose.ui.unit.Dp, height: androidx.compose.ui.unit.Dp, onAdd: () -> Unit) {
  val outline = MaterialTheme.colorScheme.outline
  val shape = MaterialTheme.shapes.medium
  val label = tr(S.library_pin_something)
  val source = remember { MutableInteractionSource() }
  Box(
    Modifier.size(width, height).testTag("add-pin").pressed(source, Press.Card).focusRing(source, shape).clip(shape)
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
        outline, Offset(w, w), Size(size.width - 2 * w, size.height - 2 * w), CornerRadius(shape.topStart.toPx(size, this) - w),
        style = Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx()))), alpha = .7f,
      )
    }
    Icon(LibraryIcons.Add, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}
