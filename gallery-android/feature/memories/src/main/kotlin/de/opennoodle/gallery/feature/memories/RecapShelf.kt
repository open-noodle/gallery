package de.opennoodle.gallery.feature.memories

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import de.opennoodle.gallery.core.api.RecapList
import de.opennoodle.gallery.core.api.RecapPhoto
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy

/** All time, and then every year, the newest first. [inset]: how far the page has moved it in, which its cards scroll out into. */
@Composable
internal fun RecapShelf(list: RecapList, stage: MemoryStage, modifier: Modifier = Modifier, inset: Dp = 0.dp) {
  val words = rememberRecapWords(null)
  Column(modifier.fillMaxWidth().testTag("recap-shelf")) {
    Text(
      tr(S.recaps), Modifier.padding(start = SIDE - inset + 4.dp, bottom = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
    )
    LazyRow(Modifier.outBy(inset).testTag("recaps"), contentPadding = PaddingValues(horizontal = SIDE), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      item("all") {
        val title = tr(S.recap_all_time)
        RecapCard(title, words.photos(list.allTimeCount), "$title, ${words.photos(list.allTimeCount)}", 210.dp, "recap:all-time", { stage.openRecap(null) }) {
          Row(Modifier.fillMaxSize()) {
            for (cover in list.years.mapNotNull { it.cover }.take(4)) RecapPicture(cover, stage.pictures, Modifier.weight(1f).fillMaxHeight())
          }
        }
      }
      items(list.years, { it.year }) { one ->
        RecapCard("${one.year}", words.number(one.count), "${one.year}, ${words.photos(one.count)}", 126.dp, "recap:${one.year}", { stage.openRecap(one.year) }) {
          one.cover?.let { RecapPicture(it, stage.pictures, Modifier.fillMaxSize()) }
        }
      }
    }
  }
}

@Composable
private fun RecapCard(title: String, text: String, label: String, width: Dp, tag: String, onOpen: () -> Unit, picture: @Composable () -> Unit) {
  val source = remember { MutableInteractionSource() }
  val shape = RoundedCornerShape(CardRadius)
  Box(
    Modifier.size(width, CARD_HEIGHT).testTag(tag).clickable(source, null, role = Role.Button, onClickLabel = tr(S.open), onClick = onOpen).semantics { contentDescription = label }
      .focusRing(source, shape).pressed(source, Press.Card).clip(shape).background(Color.DarkGray),
  ) {
    picture()
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(.4f to Color.Transparent, 1f to Color.Black.copy(.7f))))
    Column(Modifier.align(Alignment.BottomStart).padding(12.dp).clearAndSetSemantics { }) {
      OneLine(title, MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
      OneLine(text, MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
    }
  }
}

/** Smaller where it does not fit. */
@Composable
private fun OneLine(text: String, style: TextStyle) =
  Text(text, color = OnPhoto.content, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis, autoSize = TextAutoSize.StepBased(style.fontSize * .4f, style.fontSize, .5.sp))

/** Wider than its place by [by] on both sides. */
private fun Modifier.outBy(by: Dp) = layout { measurable, constraints ->
  val out = by.roundToPx()
  val row = measurable.measure(constraints.offset(horizontal = 2 * out))
  layout(constraints.constrainWidth(row.width - 2 * out), row.height) { row.place(-out, 0) }
}

/** A photo that fills the place it is given. [isLarge]: as large as the page. */
@Composable
internal fun RecapPicture(photo: RecapPhoto, pictures: MemoryPictures, modifier: Modifier = Modifier, isLarge: Boolean = false) {
  val details = photo.details
  val policy = LocalMotionPolicy.current
  BoxWithConstraints(modifier.background(Color(pictures.color(details)))) {
    // Cut to its place, either side may be the one that has to reach.
    val side = maxOf(constraints.maxWidth, constraints.maxHeight).coerceIn(1, LARGEST)
    var shown by remember(photo) { mutableStateOf<Bitmap?>((if (isLarge) pictures.full(details) else null) ?: pictures.card(details)) }
    val seen = remember(photo) { Animatable(if (shown == null) 0f else 1f) }
    LaunchedEffect(photo, side) {
      (if (isLarge) pictures.loadFull(details, side) else pictures.loadCard(details, side))?.let { shown = it }
      if (shown != null && seen.value < 1f) policy.fading { seen.animateTo(1f, policy.fade()) }
    }
    shown?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize().graphicsLayer { alpha = seen.value }, contentScale = ContentScale.Crop) }
  }
}

private val SIDE = 14.dp
private val CARD_HEIGHT = 176.dp

/** About what the shelf takes of a page. */
internal val RecapShelfRoom = 230.dp
private const val LARGEST = 1440
