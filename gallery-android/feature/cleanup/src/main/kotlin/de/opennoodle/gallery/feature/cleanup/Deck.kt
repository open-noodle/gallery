package de.opennoodle.gallery.feature.cleanup

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.cleanup.CleanupPhoto
import de.opennoodle.gallery.core.rest.cleanup.CleanupQueue
import de.opennoodle.gallery.core.rest.cleanup.Mark
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Where a card goes, and what it means. Down means nothing. */
internal enum class Throw(val mark: Mark) { Right(Mark.Keep), Left(Mark.Trash), Up(Mark.Favorite) }

/** The deck's thresholds: 28% across, 16% up, or 800 dp/s that way. */
internal object DeckRules {
  const val ACROSS = .28f
  const val UP = .16f
  const val FLING_DP = 800f

  /** Where a release at [offset] with [velocity] throws, or null to spring back. [width], [height] of the card, in pixels. */
  fun decide(offset: Offset, velocity: Offset, width: Float, height: Float, flingPx: Float): Throw? {
    val across = abs(offset.x) >= width * ACROSS || abs(velocity.x) >= flingPx && abs(velocity.x) > abs(velocity.y)
    val up = -offset.y >= height * UP || -velocity.y >= flingPx && abs(velocity.y) > abs(velocity.x)
    return when {
      across && abs(offset.x) >= -offset.y -> if ((if (abs(offset.x) > 1f) offset.x else velocity.x) > 0) Throw.Right else Throw.Left
      up -> Throw.Up
      across -> if (offset.x > 0) Throw.Right else Throw.Left
      else -> null
    }
  }

  /** What the stamp says while dragging: the side passed, or null. */
  fun leaning(offset: Offset, width: Float, height: Float): Throw? = when {
    abs(offset.x) >= width * ACROSS && abs(offset.x) >= -offset.y -> if (offset.x > 0) Throw.Right else Throw.Left
    -offset.y >= height * UP -> Throw.Up
    else -> null
  }
}

/**
 * The deck shared by the rewind and every photo queue (`cleanup_deck.dart`): the card on top follows the finger, rotates a little, shows
 * its stamp past the threshold with one tick, and is thrown or springs back. The buttons throw it the same way. The card behind already
 * has a picture: its preview once decoded, its small one and its far look until then, so a throw never uncovers a blank.
 */
@Composable
internal fun Deck(
  cards: List<CleanupPhoto>,
  pictures: CleanupPictures,
  queue: CleanupQueue,
  buttons: Boolean,
  canUndo: Boolean,
  onDecide: (CleanupPhoto, Mark) -> Unit,
  onUndo: () -> Unit,
  onDetails: (CleanupPhoto) -> Unit,
  onOpen: ((RemoteId) -> Unit)?,
  line: @Composable (CleanupPhoto) -> String,
  modifier: Modifier = Modifier,
) {
  // The next three previews are asked for before they are on top.
  LaunchedEffect(cards.take(4).map { it.id }) { cards.take(4).forEach { pictures.preview(it, PREVIEW) } }
  if (buttons) {
    ButtonDeck(cards, pictures, queue, canUndo, onDecide, onUndo, onDetails, onOpen, line, modifier)
    return
  }
  val top = cards.firstOrNull() ?: return
  val next = cards.getOrNull(1)
  val policy = LocalMotionPolicy.current
  val haptics = LocalHaptics.current
  val scope = rememberCoroutineScope()
  val labels = Throw.entries.associateWith { it.label() }
  // The buttons throw the card on top as its drag would; it is there once the card is laid out.
  val thrower = remember { Thrower() }
  Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp), Alignment.Center) {
      val width = constraints.maxWidth.toFloat()
      val height = constraints.maxHeight.toFloat()
      val fling = with(LocalDensity.current) { DeckRules.FLING_DP.dp.toPx() }
      val offset = remember(top.id) { Animatable(Offset.Zero, Offset.VectorConverter) }
      var leaning by remember(top.id) { mutableStateOf<Throw?>(null) }
      val decide by rememberUpdatedState(onDecide)
      var flying by remember(top.id) { mutableStateOf(false) }
      fun throwIt(way: Throw) {
        if (flying) return
        flying = true
        haptics.play(Haptic.Confirm)
        scope.launch {
          val to = when (way) {
            Throw.Right -> Offset(width * 1.6f, offset.value.y)
            Throw.Left -> Offset(-width * 1.6f, offset.value.y)
            Throw.Up -> Offset(offset.value.x, -height * 1.6f)
          }
          // The card behind has its picture already: the flight waits for nothing but itself.
          if (!policy.reduced) offset.animateTo(to, policy.movement(Spring.Flight))
          decide(top, way.mark)
        }
      }
      thrower.throwIt = ::throwIt
      if (next != null) {
        Card(next, pictures, queue, Modifier.fillMaxSize().graphicsLayer { scaleX = .94f; scaleY = .94f; alpha = .85f }, line, large = true, plays = false)
      }
      Card(
        top, pictures, queue,
        Modifier.fillMaxSize().testTag("card").graphicsLayer {
          translationX = offset.value.x
          translationY = offset.value.y
          rotationZ = offset.value.x / width * 8f
        }.semantics {
          customActions = listOf(
            CustomAccessibilityAction(labels.getValue(Throw.Right)) { throwIt(Throw.Right); true },
            CustomAccessibilityAction(labels.getValue(Throw.Left)) { throwIt(Throw.Left); true },
            CustomAccessibilityAction(labels.getValue(Throw.Up)) { throwIt(Throw.Up); true },
          )
        }.pointerInput(top.id) {
          val tracker = VelocityTracker()
          detectDragGestures(
            onDragStart = { tracker.resetTracking() },
            onDragEnd = {
              val v = tracker.calculateVelocity()
              val way = DeckRules.decide(offset.value, Offset(v.x, v.y), width, height, fling)
              leaning = null
              if (way != null) throwIt(way) else scope.launch { offset.animateTo(Offset.Zero, policy.movement(Spring.Recoil)) }
            },
            onDragCancel = {
              leaning = null
              scope.launch { offset.animateTo(Offset.Zero, policy.movement(Spring.Recoil)) }
            },
          ) { change, drag ->
            change.consume()
            tracker.addPosition(change.uptimeMillis, change.position)
            scope.launch { offset.snapTo(offset.value + drag) }
            val now = DeckRules.leaning(offset.value + drag, width, height)
            if (now != leaning) {
              if (now != null) haptics.play(Haptic.ThresholdOn) else if (leaning != null) haptics.play(Haptic.ThresholdOff)
              leaning = now
            }
          }
        }.clickable { onDetails(top) },
        line, large = true,
      ) {
        Stamp(leaning)
      }
    }
    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
      DeckButton(CleanupIcons.Undo, tr(S.undo), "undo", canUndo, small = true, onClick = onUndo)
      DeckButton(CleanupIcons.Trash, Throw.Left.label(), "trash", mark = Mark.Trash) { thrower.throwIt?.invoke(Throw.Left) }
      DeckButton(CleanupIcons.Favorite, Throw.Up.label(), "favorite", mark = Mark.Favorite) { thrower.throwIt?.invoke(Throw.Up) }
      DeckButton(CleanupIcons.Keep, Throw.Right.label(), "keep", mark = Mark.Keep) { thrower.throwIt?.invoke(Throw.Right) }
      if (onOpen != null) DeckButton(CleanupIcons.Open, tr(S.cleanup_open_in_library), "open", small = true) { onOpen(top.id) }
    }
  }
}

/** Not state: read when a button is pressed. */
private class Thrower {
  var throwIt: ((Throw) -> Unit)? = null
}

@Composable
internal fun Throw.label(): String = when (this) {
  Throw.Right -> tr(S.cleanup_shortcut_keep)
  Throw.Left -> tr(S.trash)
  Throw.Up -> tr(S.favorite)
}

/** The words over a card past its threshold. */
@Composable
private fun Stamp(way: Throw?) {
  if (way == null) return
  Box(Modifier.fillMaxSize().padding(28.dp), if (way == Throw.Up) Alignment.BottomCenter else if (way == Throw.Right) Alignment.TopStart else Alignment.TopEnd) {
    Text(
      if (way == Throw.Up) "♥" else way.label().uppercase(),
      Modifier.testTag("stamp").background(way.mark.tone(), MaterialTheme.shapes.small).padding(horizontal = 14.dp, vertical = 6.dp),
      color = way.mark.onTone(), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
    )
  }
}

/** One card: the photo, the queue's signal, and the info strip. */
@Composable
internal fun Card(
  photo: CleanupPhoto,
  pictures: CleanupPictures,
  queue: CleanupQueue,
  modifier: Modifier,
  line: @Composable (CleanupPhoto) -> String,
  large: Boolean,
  /** The one in hand: its video plays. The one behind only says that it is a video. */
  plays: Boolean = true,
  over: @Composable () -> Unit = {},
) {
  // The photo's own black around a screenshot shown whole.
  Surface(modifier, shape = MaterialTheme.shapes.large, color = Color.Black, shadowElevation = 4.dp) {
    Box(Modifier.fillMaxSize()) {
      // Screenshots are shown whole at their own shape, so their text can be read.
      Photo(photo, pictures, Modifier.fillMaxSize(), large = large, fit = if (queue == CleanupQueue.Screenshots) ContentScale.Fit else ContentScale.Crop)
      if (photo.isVideo) {
        if (plays) CardVideo(photo, pictures, whole = queue == CleanupQueue.Screenshots)
        else Icon(CleanupIcons.Play, null, Modifier.align(Alignment.Center).size(64.dp).background(OnPhoto.scrim, CircleShape).padding(12.dp), tint = OnPhoto.content)
      }
      Signal(photo, queue, Modifier.align(Alignment.TopStart).padding(14.dp))
      InfoStrip(photo, line(photo), Modifier.align(Alignment.BottomStart).fillMaxWidth())
      over()
    }
  }
}

/** The queue's own word on a card: the blur reason and sharpness, or the size of a space hog. */
@Composable
private fun Signal(photo: CleanupPhoto, queue: CleanupQueue, modifier: Modifier) {
  when (queue) {
    CleanupQueue.Blurry -> photo.reason?.let { reason ->
      Column(modifier.background(OnPhoto.scrim, MaterialTheme.shapes.small).padding(horizontal = 10.dp, vertical = 6.dp).testTag("signal")) {
        Text(tr(reason.key()), color = OnPhoto.content, style = MaterialTheme.typography.labelLarge)
        photo.sharpness?.let { s ->
          Box(Modifier.padding(top = 4.dp).size(72.dp, 4.dp).background(OnPhoto.content.copy(alpha = .3f), CircleShape)) {
            Box(Modifier.fillMaxSize().graphicsLayer { scaleX = (s / 100.0).coerceIn(.02, 1.0).toFloat(); transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, .5f) }.background(OnPhoto.content, CircleShape))
          }
        }
      }
    }
    CleanupQueue.SpaceHogs -> Text(
      bytes(photo.fileSize), modifier.background(OnPhoto.scrim, MaterialTheme.shapes.small).padding(horizontal = 12.dp, vertical = 6.dp).testTag("signal"),
      color = OnPhoto.content, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
    )
    else -> Unit
  }
}

@Composable
private fun InfoStrip(photo: CleanupPhoto, line: String, modifier: Modifier) {
  Column(
    modifier.background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, OnPhoto.scrim))).padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Text(line, color = OnPhoto.content, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    val chips = listOfNotNull(city(photo), bytes(photo.fileSize), if (photo.inAlbum) tr(S.cleanup_chip_in_album) else null)
    Text(chips.joinToString(" · "), Modifier.testTag("info"), color = OnPhoto.content.copy(alpha = .85f), style = MaterialTheme.typography.bodySmall, maxLines = 2)
  }
}

/** A round button of the deck; one that marks wears its mark's tone. */
@Composable
internal fun DeckButton(icon: ImageVector, label: String, tag: String, enabled: Boolean = true, small: Boolean = false, mark: Mark? = null, onClick: () -> Unit) {
  val colors = if (mark == null) IconButtonDefaults.filledTonalIconButtonColors()
  else mark.tone().let { IconButtonDefaults.filledTonalIconButtonColors(containerColor = it.copy(alpha = .16f), contentColor = it) }
  FilledTonalIconButton(
    onClick, Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).size(if (small) 52.dp else 64.dp).testTag(tag).semantics { contentDescription = label }, enabled = enabled,
    colors = colors,
  ) { Icon(icon, null, Modifier.size(if (small) 22.dp else 30.dp)) }
}

/**
 * Button mode: the photo edge to edge, sideways swipes move between photos without marking, and a bar of large labelled buttons marks
 * the photo shown and moves on.
 */
@Composable
private fun ButtonDeck(
  cards: List<CleanupPhoto>,
  pictures: CleanupPictures,
  queue: CleanupQueue,
  canUndo: Boolean,
  onDecide: (CleanupPhoto, Mark) -> Unit,
  onUndo: () -> Unit,
  onDetails: (CleanupPhoto) -> Unit,
  onOpen: ((RemoteId) -> Unit)?,
  line: @Composable (CleanupPhoto) -> String,
  modifier: Modifier,
) {
  val pager = rememberPagerState { cards.size }
  val haptics = LocalHaptics.current
  Column(modifier) {
    HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth().testTag("pager"), key = { cards.getOrNull(it)?.id?.toString() ?: "$it" }) { page ->
      val photo = cards.getOrNull(page) ?: return@HorizontalPager
      Card(photo, pictures, queue, Modifier.fillMaxSize().padding(horizontal = 8.dp).clickable { onDetails(photo) }, line, large = true, plays = page == pager.currentPage)
    }
    val shown = cards.getOrNull(pager.currentPage.coerceAtMost(cards.lastIndex))
    Row(Modifier.fillMaxWidth().padding(12.dp), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
      LabelledButton(CleanupIcons.Undo, tr(S.undo), "undo", canUndo) { onUndo() }
      LabelledButton(CleanupIcons.Trash, tr(S.trash), "trash", shown != null, Mark.Trash) { shown?.let { haptics.play(Haptic.Confirm); onDecide(it, Mark.Trash) } }
      LabelledButton(CleanupIcons.Favorite, tr(S.favorite), "favorite", shown != null, Mark.Favorite) { shown?.let { haptics.play(Haptic.Confirm); onDecide(it, Mark.Favorite) } }
      LabelledButton(CleanupIcons.Keep, tr(S.cleanup_shortcut_keep), "keep", shown != null, Mark.Keep) { shown?.let { haptics.play(Haptic.Confirm); onDecide(it, Mark.Keep) } }
      if (onOpen != null && shown != null) LabelledButton(CleanupIcons.Open, tr(S.cleanup_open_in_library), "open") { onOpen(shown.id) }
    }
  }
}

@Composable
private fun LabelledButton(icon: ImageVector, label: String, tag: String, enabled: Boolean = true, mark: Mark? = null, onClick: () -> Unit) {
  val ink = (mark?.tone() ?: MaterialTheme.colorScheme.onSurface).let { if (enabled) it else it.copy(alpha = .38f) }
  Column(
    Modifier.clip(MaterialTheme.shapes.medium).clickable(enabled = enabled, onClick = onClick).heightIn(min = 64.dp).padding(8.dp).testTag(tag),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Icon(icon, null, tint = ink)
    Text(label, color = ink, style = MaterialTheme.typography.labelMedium, maxLines = 1)
  }
}
