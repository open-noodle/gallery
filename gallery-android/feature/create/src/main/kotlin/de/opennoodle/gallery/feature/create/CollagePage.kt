package de.opennoodle.gallery.feature.create

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.horizontalScrollAxisRange
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.verticalScrollAxisRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.create.Collage
import de.opennoodle.gallery.core.model.create.CollageFrame
import de.opennoodle.gallery.core.model.create.CollageLayout
import de.opennoodle.gallery.core.model.create.CollageMaker
import de.opennoodle.gallery.core.model.create.CreatePhoto
import de.opennoodle.gallery.ui.design.components.EmptyState
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.Notice
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.largePageBottom
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import kotlin.math.cos
import kotlin.math.sin

/** The collage maker: the page, the photos to choose from, and how it looks. */
@Composable
fun CollagePage(ports: CreatePorts, start: Route.Collage, onBack: () -> Unit) {
  val first = remember(start) { CollageMaker.of(start.photos, start.count, start.title) }
  if (first == null) return LargePage(tr(S.create_collage), onBack, Modifier.testTag("collage")) { EmptyState(CreateIcons.Collage, tr(S.collage_too_few), null) }
  CollagePage(rememberSaveable(ports, start, saver = remember(ports) { CollageModel.saver(ports) }) { CollageModel(ports, first) }, onBack)
}

@Composable
internal fun CollagePage(model: CollageModel, onBack: () -> Unit) {
  val haptics = LocalHaptics.current
  LaunchedEffect(model, model.maker.chosen) { model.load() }
  LaunchedEffect(model.saving) {
    when (model.saving) {
      is CollageModel.Saving.Done -> haptics.play(Haptic.Confirm)
      CollageModel.Saving.Failed -> haptics.play(Haptic.Reject)
      CollageModel.Saving.None, CollageModel.Saving.Busy -> Unit
    }
  }
  LargePage(
    tr(S.create_collage), onBack, Modifier.testTag("collage"),
    actions = { MainButton(tr(S.save), { model.save() }, Modifier.testTag("collage-save"), busy = model.saving == CollageModel.Saving.Busy, fill = false, small = true) },
  ) {
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).imePadding(), Alignment.TopCenter) {
      val isWide = maxWidth >= 720.dp
      // The whole page is seen at once, also on a phone that lies.
      val most = minOf(620.dp, maxHeight * .72f)
      val edges = Modifier.verticalScroll(rememberScrollState()).padding(top = largePageTop(), bottom = largePageBottom())
      if (isWide) {
        Row(edges.widthIn(max = 1100.dp).padding(horizontal = 6.dp), Arrangement.spacedBy(20.dp)) {
          Column(Modifier.weight(1f), Arrangement.spacedBy(18.dp)) { PageAndPhotos(model, most) }
          Column(Modifier.widthIn(max = 340.dp).weight(.7f), Arrangement.spacedBy(22.dp)) { Design(model) }
        }
      } else {
        Column(edges.fillMaxWidth(), Arrangement.spacedBy(20.dp)) {
          PageAndPhotos(model, most)
          Design(model)
        }
      }
    }
  }
}

internal val Side = 18.dp

@Composable
private fun PageAndPhotos(model: CollageModel, most: Dp) {
  when (val saving = model.saving) {
    CollageModel.Saving.None, CollageModel.Saving.Busy -> Unit
    CollageModel.Saving.Failed -> Problem(tr(S.collage_save_failed), Modifier.padding(horizontal = Side).testTag("collage-failed"))
    is CollageModel.Saving.Done -> Notice(
      tr(if (saving.outcome == CollageOutcome.Uploaded) S.collage_saved else S.collage_waiting), Modifier.padding(horizontal = Side).testTag("collage-saved"),
      warning = false,
    )
  }
  Box(Modifier.fillMaxWidth().padding(horizontal = Side), Alignment.Center) {
    Page(model, Modifier.heightIn(max = most).aspectRatio(model.maker.design.ratio.toFloat()))
  }
  Box(Modifier.fillMaxWidth().padding(horizontal = Side)) { Selected(model) }
  Strip(model)
}

/** The page itself. A frame is tapped to select its photo, which is then dragged and pinched in it. */
@Composable
private fun Page(model: CollageModel, modifier: Modifier) {
  val maker = model.maker
  val frames = maker.frames
  // A collage is a picture: it does not turn around with the language, and neither does the box its photos lie in.
  CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    BoxWithConstraints(modifier.shadow(8.dp, MaterialTheme.shapes.extraSmall).clip(MaterialTheme.shapes.extraSmall)) {
      val unit = maxWidth / Collage.PAGE_WIDTH.toFloat()
      val pixels = with(LocalDensity.current) { unit.toPx() }
      Canvas(Modifier.fillMaxSize()) {
        drawIntoCanvas { canvas ->
          val drawing = CollageDrawing(maker.design, frames, size.width.toDouble())
          drawing.begin(canvas.nativeCanvas)
          maker.chosen.forEachIndexed { index, id -> drawing.photo(canvas.nativeCanvas, index, model.pictures[id], maker.viewOf(id)) }
          drawing.end(canvas.nativeCanvas)
        }
      }
      frames.forEachIndexed { index, frame -> Spot(model, index, frame, unit, pixels, isSelected = maker.selected == index) }
    }
  }
}

@Composable
private fun Spot(model: CollageModel, index: Int, frame: CollageFrame, unit: Dp, pixels: Float, isSelected: Boolean) {
  val haptics = LocalHaptics.current
  val box = frame.box
  val shape: Shape = if (frame.isRound) CircleShape else MaterialTheme.shapes.extraSmall
  val label = tr(S.collage_photo_number, "number" to index + 1)
  val turn by rememberUpdatedState(Math.toRadians(frame.turn))
  val perUnit by rememberUpdatedState(pixels)
  Box(
    Modifier.absoluteOffset(unit * box.x.toFloat(), unit * box.y.toFloat()).size(unit * box.width.toFloat(), unit * box.height.toFloat()).rotate(frame.turn.toFloat())
      .testTag("collage-frame-$index").clip(shape)
      .then(if (isSelected) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape) else Modifier)
      .selectable(isSelected, role = Role.Button) {
        haptics.play(Haptic.Tick)
        model.change { it.select(index) }
      }
      // Only a selected photo takes the finger: the page scrolls under any other.
      .then(
        if (!isSelected) Modifier else Modifier.pointerInput(model, index) {
          detectTransformGestures { _, pan, zoom, _ ->
            // Told in the frame's own directions, which turn with it.
            val x = pan.x * cos(turn) - pan.y * sin(turn)
            val y = pan.x * sin(turn) + pan.y * cos(turn)
            model.change { maker ->
              val zoomed = if (zoom == 1f) maker else maker.zoom(index, maker.viewOf(maker.chosen[index]).zoom * zoom)
              zoomed.drag(index, x / perUnit, y / perUnit)
            }
          }
        },
      )
      .semantics {
        contentDescription = label
        if (isSelected) {
          // Two fingers move it, with TalkBack. Where it is in its frame is seen, not said.
          horizontalScrollAxisRange = ScrollAxisRange({ .5f }, { 1f })
          verticalScrollAxisRange = ScrollAxisRange({ .5f }, { 1f })
          scrollBy { x, y ->
            model.change { it.drag(index, -x / perUnit.toDouble(), -y / perUnit.toDouble()) }
            true
          }
        }
      },
  )
}

/** What can be done with the photo in the selected frame, or what to do first. */
@Composable
private fun Selected(model: CollageModel) {
  val maker = model.maker
  val index = maker.selected
  if (index == null) {
    Text(
      tr(S.collage_hint), Modifier.fillMaxWidth().heightIn(min = 48.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
      style = MaterialTheme.typography.bodyMedium,
    )
    return
  }
  val zoom = tr(S.collage_zoom)
  Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    Icon(Icons.ZoomOut, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Slider(
      maker.viewOf(maker.chosen[index]).zoom.toFloat(), { to -> model.change { it.zoom(index, to.toDouble()) } },
      Modifier.weight(1f).testTag("collage-zoom").semantics { contentDescription = zoom }, valueRange = 1f..Collage.MAX_ZOOM.toFloat(),
    )
    Icon(Icons.ZoomIn, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    RoundButton(Icons.Delete, tr(S.remove), "collage-remove", enabled = maker.canRemove) { model.change { it.remove(index) } }
  }
}

/** All the photos there are to choose from. */
@Composable
private fun Strip(model: CollageModel) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
  val maker = model.maker
  Text(
    if (maker.selected == null) tr(S.collage_count, "count" to maker.chosen.size, "total" to Collage.MAX_PHOTOS) else tr(S.collage_replace_hint),
    Modifier.padding(horizontal = Side), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
  )
  LazyRow(Modifier.fillMaxWidth().testTag("collage-choices"), contentPadding = PaddingValues(horizontal = Side), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    itemsIndexed(maker.photos, { _, photo -> photo.id.toString() }) { index, photo -> Choice(model, index, photo) }
  }
}

@Composable
private fun Choice(model: CollageModel, index: Int, photo: CreatePhoto) {
  val maker = model.maker
  val isChosen = photo.id in maker.chosen
  val isOff = maker.selected == null && (if (isChosen) !maker.canRemove else !maker.canAdd)
  LaunchedEffect(model, photo.id) { model.loadSmall(photo) }
  StripPicture(model.small[photo.id], index, "collage-choice-$index", isChosen, !isOff, if (isOff && !isChosen) .4f else 1f) { model.change { it.choose(photo.id) } }
}

/** One of the photos to choose from. */
@Composable
internal fun StripPicture(picture: Bitmap?, index: Int, tag: String, isChosen: Boolean, isEnabled: Boolean, opacity: Float, isVideo: Boolean = false, onTap: () -> Unit) {
  val haptics = LocalHaptics.current
  val colors = MaterialTheme.colorScheme
  val source = remember { MutableInteractionSource() }
  val shape = MaterialTheme.shapes.small
  val label = listOfNotNull(tr(S.collage_photo_number, "number" to index + 1), if (isVideo) tr(S.video) else null).joinToString()
  Box(
    Modifier.size(64.dp).testTag(tag).focusRing(source, shape).pressed(source, Press.Tile).clip(shape)
      .selectable(isChosen, source, null, enabled = isEnabled, role = Role.Checkbox) {
        haptics.play(Haptic.Tick)
        onTap()
      }
      .semantics { contentDescription = label }.alpha(opacity),
  ) {
    FadedPicture(picture, Modifier.fillMaxSize())
    if (isVideo) {
      Icon(
        Icons.Videocam, null, Modifier.align(Alignment.BottomStart).padding(5.dp).size(18.dp).background(OnPhoto.scrim, CircleShape).padding(3.dp), tint = OnPhoto.content,
      )
    }
    if (isChosen) {
      Box(Modifier.fillMaxSize().border(3.dp, colors.primary, shape))
      Icon(Icons.Check, null, Modifier.align(Alignment.TopEnd).padding(5.dp).size(18.dp).background(colors.primary, CircleShape).padding(2.dp), tint = colors.onPrimary)
    }
  }
}

/** Layout, shape, background, spacing, corners and title. */
@Composable
private fun Design(model: CollageModel) {
  val maker = model.maker
  val design = maker.design
  Choices(S.collage_layout) {
    CollageLayout.entries.forEachIndexed { index, layout ->
      Chip(design.layout == layout, tr(S.collage_layout_number, "number" to index + 1), "collage-layout-${layout.id}", { model.change { it.withLayout(layout) } }) {
        LayoutPicture(layout, maker)
      }
    }
  }
  Choices(S.collage_shape) {
    for ((label, ratio) in Collage.shapes) {
      Chip(design.ratio == ratio, label, "collage-shape-$label", { model.change { it.with(it.design.copy(ratio = ratio)) } }) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Box(Modifier.size(24.dp), Alignment.Center) {
            Box(Modifier.aspectRatio(ratio.toFloat(), matchHeightConstraintsFirst = ratio < 1).border(2.dp, MaterialTheme.colorScheme.onSurface, MaterialTheme.shapes.extraSmall))
          }
          Text(label, style = MaterialTheme.typography.labelSmall)
        }
      }
    }
  }
  Choices(S.collage_background) {
    Collage.backgrounds.forEachIndexed { index, background ->
      Chip(
        design.background == background, tr(S.collage_background_number, "number" to index + 1), "collage-background-$index",
        { model.change { it.with(it.design.copy(background = background)) } }, isRound = true,
      ) {
        Box(Modifier.size(34.dp).background(Color(CollageDrawing.opaque(background)), CircleShape).border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape))
      }
    }
  }
  Amount(S.collage_spacing, design.gap, 40f, "collage-spacing") { gap -> model.change { it.with(it.design.copy(gap = gap)) } }
  Amount(S.collage_corners, design.corners, 80f, "collage-corners") { corners -> model.change { it.with(it.design.copy(corners = corners)) } }
  OutlinedTextField(
    design.title, { title -> model.change { it.with(it.design.copy(title = title.take(80))) } },
    Modifier.fillMaxWidth().padding(horizontal = Side).testTag("collage-title"), label = { Text(tr(S.collage_title)) }, singleLine = true,
    keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
  )
}

@Composable
internal fun Choices(title: StringKey, content: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
  Text(tr(title), Modifier.padding(horizontal = Side).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
  Row(
    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup().padding(horizontal = Side), Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
  ) { content() }
}

@Composable
internal fun Chip(isOn: Boolean, label: String, tag: String, onClick: () -> Unit, isRound: Boolean = false, content: @Composable () -> Unit) {
  val haptics = LocalHaptics.current
  val colors = MaterialTheme.colorScheme
  val source = remember { MutableInteractionSource() }
  val shape: Shape = if (isRound) CircleShape else MaterialTheme.shapes.small
  Box(
    Modifier.size(if (isRound) 48.dp else 64.dp).testTag(tag).focusRing(source, shape).pressed(source, Press.Control).clip(shape)
      .then(if (isRound) Modifier else Modifier.background(colors.surfaceContainerHighest))
      .then(if (isOn) Modifier.border(3.dp, colors.primary, shape) else Modifier)
      .selectable(isOn, source, null, role = Role.RadioButton) {
        haptics.play(Haptic.Tick)
        onClick()
      }
      .semantics(mergeDescendants = true) { contentDescription = label },
    Alignment.Center,
  ) { content() }
}

@Composable
private fun LayoutPicture(layout: CollageLayout, maker: CollageMaker) {
  val page = maker.design.page.copy(gap = 30.0)
  val frames = remember(layout, maker.chosen.size, page) { Collage.frames(layout, maker.chosen.size, page) }
  val ink = MaterialTheme.colorScheme.onSurfaceVariant
  Box(Modifier.size(46.dp), Alignment.Center) {
    Canvas(Modifier.aspectRatio(page.ratio.toFloat(), matchHeightConstraintsFirst = page.ratio < 1)) {
      val scale = size.width / Collage.PAGE_WIDTH.toFloat()
      for (frame in frames) {
        val place = Offset(frame.box.x.toFloat() * scale, frame.box.y.toFloat() * scale)
        val large = Size(frame.box.width.toFloat() * scale, frame.box.height.toFloat() * scale)
        rotate(frame.turn.toFloat(), Offset(place.x + large.width / 2, place.y + large.height / 2)) {
          if (frame.isRound) drawOval(ink, place, large) else drawRoundRect(ink, place, large, CornerRadius(1.5.dp.toPx()))
        }
      }
    }
  }
}

@Composable
private fun Amount(name: StringKey, value: Double, most: Float, tag: String, onMove: (Double) -> Unit) = Column(Modifier.fillMaxWidth().padding(horizontal = Side)) {
  val label = tr(name)
  Text(label, style = MaterialTheme.typography.titleMedium)
  Slider(value.toFloat(), { onMove(it.toDouble()) }, Modifier.fillMaxWidth().testTag(tag).semantics { contentDescription = label }, valueRange = 0f..most)
}
