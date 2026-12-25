package de.opennoodle.gallery.feature.create

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.horizontalScrollAxisRange
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.verticalScrollAxisRange
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.create.Collage
import de.opennoodle.gallery.core.model.create.CollageAxis
import de.opennoodle.gallery.core.model.create.CollageBox
import de.opennoodle.gallery.core.model.create.CollageFrame
import de.opennoodle.gallery.core.model.create.CollageLine
import de.opennoodle.gallery.core.model.create.CollageMaker
import de.opennoodle.gallery.core.model.create.CollagePoint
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
import de.opennoodle.gallery.ui.design.strings.tr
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
    val naming = remember { FocusRequester() }
    // Counts the taps on the title. Its words get the focus once the tap is over: a tap may take the focus itself.
    var names by remember { mutableIntStateOf(0) }
    LaunchedEffect(names) { if (names > 0) naming.requestFocus() }
    val sides = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
    BoxWithConstraints(sides, Alignment.TopCenter) {
      // The page stays in view while its looks are changed. Told before the keyboard takes its part, which must not turn the page around.
      val isBeside = maxWidth >= 720.dp || (maxWidth > maxHeight && maxHeight < 480.dp)
      // The bar's shade reaches a little below it.
      val top = largePageTop() + 10.dp
      if (isBeside) {
        Row(Modifier.imePadding().widthIn(max = 1100.dp).fillMaxHeight().padding(horizontal = 6.dp), Arrangement.spacedBy(20.dp)) {
          Column(Modifier.weight(1f).padding(top = top, bottom = largePageBottom()), Arrangement.spacedBy(12.dp)) {
            Saved(model)
            PageInView(model, { names++ }, Modifier.weight(1f, fill = false).heightIn(max = 620.dp))
            Box(Modifier.fillMaxWidth().padding(horizontal = Side)) { Selected(model) }
          }
          Column(
            Modifier.widthIn(max = 340.dp).weight(.7f).verticalScroll(rememberScrollState()).padding(top = top, bottom = largePageBottom()), Arrangement.spacedBy(22.dp),
          ) {
            Strip(model)
            CollageControls(model, naming)
          }
        }
      } else {
        BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
          val most = max(170.dp, (maxHeight - top) * .46f)
          Column(Modifier.padding(top = top)) {
            Column(Modifier.heightIn(max = most).padding(bottom = 12.dp), Arrangement.spacedBy(12.dp)) {
              Saved(model)
              PageInView(model, { names++ }, Modifier.weight(1f, fill = false))
            }
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = largePageBottom()), Arrangement.spacedBy(20.dp)) {
              Box(Modifier.fillMaxWidth().padding(horizontal = Side)) { Selected(model) }
              Strip(model)
              CollageControls(model, naming)
            }
          }
        }
      }
    }
  }
}

internal val Side = 18.dp

@Composable
private fun Saved(model: CollageModel) {
  when (val saving = model.saving) {
    CollageModel.Saving.None, CollageModel.Saving.Busy -> Unit
    CollageModel.Saving.Failed -> Problem(tr(S.collage_save_failed), Modifier.padding(horizontal = Side).testTag("collage-failed"))
    is CollageModel.Saving.Done -> Notice(
      tr(if (saving.outcome == CollageOutcome.Uploaded) S.collage_saved else S.collage_waiting), Modifier.padding(horizontal = Side).testTag("collage-saved"),
      warning = false,
    )
  }
}

@Composable
private fun PageInView(model: CollageModel, onName: () -> Unit, modifier: Modifier) =
  Box(modifier.fillMaxWidth().padding(horizontal = Side), Alignment.Center) { Page(model, onName, Modifier.aspectRatio(model.maker.design.ratio.toFloat())) }

/**
 * The page itself. A frame is tapped to select its photo, which is then dragged and pinched in it. While none is, the lines between the
 * photos of a grid can be pulled. The title goes where it is dragged; a tap on it leads to its words.
 */
@Composable
private fun Page(model: CollageModel, onName: () -> Unit, modifier: Modifier) {
  val maker = model.maker
  val frames = maker.frames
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
    // A collage is a picture: it does not turn around with the language.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
      frames.forEachIndexed { index, frame -> Spot(model, index, frame, unit, pixels, isSelected = maker.selected == index) }
      if (maker.selected == null) {
        val lines = maker.lines
        lines.forEachIndexed { index, line -> Handle(model, index, line, unit, pixels, line.isCrossed(lines)) }
      }
      CollageTitle.of(maker.design)?.let { TitleSpot(model, it.box, unit, pixels, onName) }
    }
  }
}

@Composable
private fun Spot(model: CollageModel, index: Int, frame: CollageFrame, unit: Dp, pixels: Float, isSelected: Boolean) {
  val haptics = LocalHaptics.current
  val box = frame.box
  val shape: Shape = frame.outline?.let { Corners(it, box) } ?: if (frame.isRound) CircleShape else MaterialTheme.shapes.extraSmall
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
      // Only a selected photo takes the finger.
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

/** Four corners in parts of a box. */
internal class Corners(private val outline: List<CollagePoint>, private val box: CollageBox) : Shape {
  override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) = Outline.Generic(
    Path().apply {
      outline.forEachIndexed { corner, point ->
        val x = ((point.x - box.x) / box.width).toFloat() * size.width
        val y = ((point.y - box.y) / box.height).toFloat() * size.height
        if (corner == 0) moveTo(x, y) else lineTo(x, y)
      }
      close()
    },
  )
}

/** A finger's room around a point of the page, at least as large as one needs. */
private fun Modifier.around(x: Dp, y: Dp, width: Dp, height: Dp): Modifier {
  val wide = max(width, 48.dp)
  val high = max(height, 48.dp)
  return absoluteOffset(x - wide / 2, y - high / 2).size(wide, high)
}

/** What a line between photos is pulled by: at its middle, or beside it where another line crosses. */
@Composable
private fun Handle(model: CollageModel, index: Int, line: CollageLine, unit: Dp, pixels: Float, isCrossed: Boolean) {
  val colors = MaterialTheme.colorScheme
  val isUpright = line.axis == CollageAxis.X
  val along = if (isCrossed) .25f else .5f
  val grip = min(34.dp, unit * (if (isUpright) line.box.height else line.box.width).toFloat() * .5f)
  val now by rememberUpdatedState(line)
  val perUnit by rememberUpdatedState(pixels)
  val label = tr(S.collage_move_line)
  Box(
    Modifier.around(
      unit * (line.box.x + line.box.width * along).toFloat(), unit * (line.box.y + line.box.height * along).toFloat(),
      if (isUpright) 0.dp else grip, if (isUpright) grip else 0.dp,
    ).testTag("collage-line-$index")
      .pointerInput(model, line.id, index) {
        var to = 0.0
        detectDragGestures({ to = now.at }) { change, by ->
          change.consume()
          to += (if (isUpright) by.x else by.y) / perUnit / now.length
          model.change { it.move(now, to) }
        }
      }
      .semantics {
        contentDescription = label
        progressBarRangeInfo = ProgressBarRangeInfo(line.at.toFloat(), line.min.toFloat()..line.max.toFloat())
        setProgress { to ->
          model.change { it.move(now, to.toDouble()) }
          true
        }
      },
    Alignment.Center,
  ) {
    Box(
      Modifier.size(if (isUpright) 8.dp else grip, if (isUpright) grip else 8.dp).shadow(1.dp, CircleShape).background(colors.primary, CircleShape)
        .border(1.dp, colors.onPrimary, CircleShape),
    )
  }
}

/** Over the title, wherever that is. */
@Composable
private fun TitleSpot(model: CollageModel, box: CollageBox, unit: Dp, pixels: Float, onName: () -> Unit) {
  val height = model.maker.design.page.height
  val middle = CollagePoint((box.x + box.width / 2) / Collage.PAGE_WIDTH, (box.y + box.height / 2) / height)
  val now by rememberUpdatedState(middle)
  val across by rememberUpdatedState(Offset(pixels * Collage.PAGE_WIDTH.toFloat(), pixels * height.toFloat()))
  val label = tr(S.collage_move_title)
  Box(
    Modifier.around(unit * (box.x + box.width / 2).toFloat(), unit * (box.y + box.height / 2).toFloat(), unit * box.width.toFloat(), unit * box.height.toFloat())
      .testTag("collage-move-title")
      .clickable(remember { MutableInteractionSource() }, null, role = Role.Button, onClick = onName)
      .pointerInput(model) {
        var to = CollagePoint(0.0, 0.0)
        detectDragGestures({ to = now }) { change, by ->
          change.consume()
          to = CollagePoint(to.x + by.x / across.x, to.y + by.y / across.y)
          model.change { it.moveTitle(to) }
        }
      }
      .semantics {
        contentDescription = label
        // Two fingers move it, with TalkBack.
        horizontalScrollAxisRange = ScrollAxisRange({ .5f }, { 1f })
        verticalScrollAxisRange = ScrollAxisRange({ .5f }, { 1f })
        scrollBy { x, y ->
          model.change { it.moveTitle(CollagePoint(now.x - x / across.x, now.y - y / across.y)) }
          true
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
      if (maker.lines.isEmpty()) tr(S.collage_hint) else tr(S.collage_hint) + " " + tr(S.collage_line_hint), Modifier.fillMaxWidth().heightIn(min = 48.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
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
  val haptics = LocalHaptics.current
  val maker = model.maker
  val colors = MaterialTheme.colorScheme
  val isChosen = photo.id in maker.chosen
  val isOff = maker.selected == null && (if (isChosen) !maker.canRemove else !maker.canAdd)
  val source = remember { MutableInteractionSource() }
  val shape = MaterialTheme.shapes.small
  val label = tr(S.collage_photo_number, "number" to index + 1)
  LaunchedEffect(model, photo.id) { model.loadSmall(photo) }
  Box(
    Modifier.size(64.dp).testTag("collage-choice-$index").focusRing(source, shape).pressed(source, Press.Tile).clip(shape)
      .selectable(isChosen, source, null, enabled = !isOff, role = Role.Checkbox) {
        haptics.play(Haptic.Tick)
        model.change { it.choose(photo.id) }
      }
      .semantics { contentDescription = label }.alpha(if (isOff && !isChosen) .4f else 1f),
  ) {
    FadedPicture(model.small[photo.id], Modifier.fillMaxSize())
    if (isChosen) {
      Box(Modifier.fillMaxSize().border(3.dp, colors.primary, shape))
      Icon(Icons.Check, null, Modifier.align(Alignment.TopEnd).padding(5.dp).size(18.dp).background(colors.primary, CircleShape).padding(2.dp), tint = colors.onPrimary)
    }
  }
}
