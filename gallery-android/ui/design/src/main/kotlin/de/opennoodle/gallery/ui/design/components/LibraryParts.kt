package de.opennoodle.gallery.ui.design.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy

// The parts several features draw alike: a face, an album's row, the skeleton of rows to come, a
// tag's chip and a row of stars. Each feature hands them its data; none draws its own copy.

/** One face's picture as a page gets it: [key] tells pictures apart, [peek] is what is in memory, [load] reads it. */
class FacePicture(val key: Any, val peek: () -> ImageBitmap?, val load: suspend () -> ImageBitmap?)

/**
 * Somebody's face in a circle, or their initial, a paw for a pet, a person for no name. Says nothing by itself. [isOnline]: what failed
 * is tried again when it changes.
 */
@Composable
fun Face(name: String, isPet: Boolean, size: Dp, picture: FacePicture?, modifier: Modifier = Modifier, isOnline: Boolean = true) {
  var shownPicture by remember(picture?.key) { mutableStateOf(picture?.peek?.invoke()) }
  val policy = LocalMotionPolicy.current
  // What was in memory is simply there.
  val shown = remember(picture?.key) { Animatable(if (shownPicture == null) 0f else 1f) }
  LaunchedEffect(picture?.key, isOnline) {
    if (picture == null) return@LaunchedEffect
    if (shownPicture == null) shownPicture = picture.load()
    if (shownPicture != null && shown.value < 1f) policy.fading { shown.animateTo(1f, policy.fade()) }
  }
  Box(modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh).clearAndSetSemantics { }, Alignment.Center) {
    if (shownPicture == null || shown.value < 1f) Nobody(name, isPet, size)
    shownPicture?.let { Image(it, null, Modifier.fillMaxSize().graphicsLayer { alpha = shown.value }, contentScale = ContentScale.Crop) }
  }
}

@Composable
private fun Nobody(name: String, isPet: Boolean, size: Dp) {
  val ink = MaterialTheme.colorScheme.onSurfaceVariant
  when {
    isPet -> Icon(Icons.Pets, null, Modifier.size(size * .45f), tint = ink)
    name.isNotBlank() -> {
      // Part of a picture, so it does not follow the font size.
      val letter = with(LocalDensity.current) { (size * .4f).toSp() }
      // design: the letter is part of the face's picture and scales with it
      Text(faceInitial(name), color = ink, fontSize = letter, lineHeight = letter, fontWeight = FontWeight.Bold)
    }
    else -> Icon(Icons.Person, null, Modifier.size(size * .5f), tint = ink)
  }
}

/** A letter beyond the first 65,536 is two characters. */
fun faceInitial(name: String): String = name.trim().let { if (it.isEmpty()) "" else it.substring(0, it.offsetByCodePoints(0, 1)).uppercase() }

/**
 * An album's or a space's row: its [cover] (60 dp, drawn by the feature, which knows its pictures), its name and [line]. [actions]
 * are what TalkBack offers besides opening it.
 */
@Composable
fun CoverRow(
  name: String, line: String, tag: String, onOpen: () -> Unit, modifier: Modifier = Modifier, actions: List<CustomAccessibilityAction> = emptyList(),
  /** A mark right after the name, as a pinned album's pin. */
  afterName: (@Composable () -> Unit)? = null,
  cover: @Composable (Modifier) -> Unit,
) {
  val source = remember { MutableInteractionSource() }
  Row(
    modifier.fillMaxWidth().heightIn(min = 72.dp).testTag(tag).clip(MaterialTheme.shapes.medium)
      .background(MaterialTheme.colorScheme.surface)
      .clickable(source, null, role = Role.Button, onClick = onOpen)
      .semantics(mergeDescendants = true) { if (actions.isNotEmpty()) customActions = actions }
      .focusRing(source, MaterialTheme.shapes.medium).pressed(source, Press.Card).padding(6.dp),
    Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
  ) {
    cover(Modifier.size(60.dp))
    Column(Modifier.weight(1f)) {
      if (afterName == null) Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
      else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        afterName()
      }
      Text(line, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
    }
  }
}

/** The shape of rows to come, at rest. Never a spinner where the shape is known. */
@Composable
fun SkeletonRows(rowHeight: Dp, modifier: Modifier = Modifier, rows: Int = 6) {
  Column(modifier.fillMaxWidth().testTag("skeleton").padding(horizontal = 14.dp).semantics { }, Arrangement.spacedBy(12.dp)) {
    repeat(rows) {
      Spacer(Modifier.fillMaxWidth().height(rowHeight).clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 1f - it * .12f)))
    }
  }
}

/** One thing to come, in its own [shape]: a face's circle, a cell. */
@Composable
fun Skeleton(modifier: Modifier = Modifier, shape: Shape = MaterialTheme.shapes.small) {
  Spacer(modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHigh))
}

/** A tag's chip. With [onRemove] it has a cross, [enabled] while it can be taken off. */
@Composable
fun TagChip(
  text: String, tag: String, modifier: Modifier = Modifier, removeLabel: String? = null, removeTag: String = "un$tag", enabled: Boolean = true, onRemove: (() -> Unit)? = null,
  /** A tap on the chip itself, read as [clickLabel]. */
  onClick: (() -> Unit)? = null, clickLabel: String? = null,
) {
  Row(
    modifier.clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer)
      .then(if (onClick != null) Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = clickLabel, onClick = onClick) else Modifier)
      .heightIn(min = 40.dp)
      .padding(start = 14.dp, end = if (onRemove != null) 2.dp else 14.dp).testTag(tag),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(text, color = MaterialTheme.colorScheme.onSecondaryContainer, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (onRemove != null) IconButton(onRemove, Modifier.size(40.dp).testTag(removeTag), enabled = enabled) {
      Icon(Icons.Close, removeLabel, Modifier.size(16.dp))
    }
  }
}

/** A rated star, wherever stars are drawn. */
// design: a rated star is gold in light and dark
val StarGold = Color(0xFFF2B53A)

/**
 * Five stars, [stars] of them filled. A tap on one rates that many; on the one that is chosen, clears it. [label] names each for
 * TalkBack. Without [onRate] it only shows.
 */
@Composable
fun StarRow(
  stars: Int, label: (Int) -> String, tag: String, modifier: Modifier = Modifier, starTag: String = "$tag-star", enabled: Boolean = true, onRate: ((Int?) -> Unit)? = null,
) {
  val haptics = LocalHaptics.current
  val rated = stars.coerceIn(0, 5)
  Row(modifier.testTag(tag), verticalAlignment = Alignment.CenterVertically) {
    for (k in 1..5) {
      val icon = if (k <= rated) Icons.StarFilled else Icons.Star
      val tint = if (k <= rated) StarGold else MaterialTheme.colorScheme.outline
      if (onRate == null) {
        Icon(icon, label(k), Modifier.padding(12.dp).size(24.dp), tint = tint)
      } else {
        IconButton(
          {
            val next = if (rated == k) null else k
            haptics.play(if (next == null) Haptic.ToggleOff else Haptic.ToggleOn)
            onRate(next)
          },
          Modifier.testTag("$starTag-$k").semantics { selected = k == rated },
          enabled = enabled,
        ) { Icon(icon, label(k), tint = tint) }
      }
    }
  }
}
