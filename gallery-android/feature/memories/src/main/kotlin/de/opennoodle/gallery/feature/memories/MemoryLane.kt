package de.opennoodle.gallery.feature.memories

import android.content.res.Configuration
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.Memories
import de.opennoodle.gallery.core.api.Memory
import de.opennoodle.gallery.core.api.MemoryKind
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import kotlin.math.min

/**
 * Today's memories in a row, for above the first photo of a grid: `Timeline(lane = …)` pins it there. Without any there is nothing,
 * and no gap. Up and down is the grid's, sideways its own.
 */
@Composable
fun MemoryLane(memories: Memories, stage: MemoryStage, modifier: Modifier = Modifier) {
  val lane by memories.lane.collectAsStateWithLifecycle(null)
  MemoryRow(lane.orEmpty(), stage, modifier)
}

@Composable
fun MemoryRow(memories: List<Memory>, stage: MemoryStage, modifier: Modifier = Modifier) {
  if (memories.isEmpty()) return
  val (w, h) = laneCard(LocalConfiguration.current)
  val radius = with(LocalDensity.current) { CardRadius.toPx() }
  val row = rememberLazyListState()
  val shown by rememberUpdatedState(memories)
  val cards = remember(radius) { PlacedCards(radius) { id -> shown.indexOfFirst { it.id == id }.let { if (it >= 0) row.scrollToItem(it) } } }
  val words = rememberWords()
  LazyRow(
    modifier.fillMaxWidth().testTag("memory-lane"), row, PaddingValues(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 14.dp),
    horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    itemsIndexed(memories, { _, memory -> "${memory.id}" }, { _, _ -> "memory" }) { k, memory ->
      MemoryCard(memory, cardText(memory, words.title(memory), words.subtitle(memory)), cards, stage, Modifier.size(w, h)) { stage.open(memories, k, cards) }
    }
  }
}

/**
 * [memories] as cards laid out by [layout] (the Collections page's memories widget, #1425): it is told how many there are and draws
 * each card by index in a place of its own. A card opens as the lane's do.
 */
@Composable
fun MemoriesLaidOut(memories: List<Memory>, stage: MemoryStage, layout: @Composable (Int, @Composable (Int, Modifier) -> Unit) -> Unit) {
  val radius = with(LocalDensity.current) { CardRadius.toPx() }
  val cards = remember(radius) { PlacedCards(radius) { } }
  val words = rememberWords()
  layout(memories.size) { k, place ->
    val memory = memories[k]
    MemoryCard(memory, cardText(memory, words.title(memory), words.subtitle(memory)), cards, stage, place) { stage.open(memories, k, cards) }
  }
}

/** The memory cards' corner, drawn on their canvas: larger than the scale's tiles, as they are posters. */
internal val CardRadius = 26.dp

/** Width and height of a card in the lane. A phone lying leaves room for photos. */
internal fun laneCard(configuration: Configuration): Pair<Dp, Dp> {
  val h = min(if (configuration.smallestScreenWidthDp >= 600) 296f else 224f, configuration.screenHeightDp * .46f)
  return (h * .78f).dp to h.dp
}

@Composable
internal fun rememberWords(): MemoryWords {
  val strings = LocalStrings.current
  return remember(strings) { MemoryWords(strings) }
}

internal fun cardText(memory: Memory, title: String, sub: String?) = CardText(title, sub, memory.facts.kind == MemoryKind.Birthday, memory.isSaved)

/** Says what it is, how many photos it has and whether it is saved. */
@Composable
internal fun MemoryCard(memory: Memory, text: CardText, cards: PlacedCards, stage: MemoryStage, modifier: Modifier, onOpen: () -> Unit) {
  val density = LocalDensity.current
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val policy = LocalMotionPolicy.current
  val cover = memory.cover.details
  val art = remember(memory.id, cover.ref.row, cover.contentVersion, text, density, rtl) { MemoryArt(cover, text, CardScale(density.density, density.density * density.fontScale, rtl), stage.pictures) }
  val online by stage.online.collectAsStateWithLifecycle()
  val side = with(density) { laneCard(LocalConfiguration.current).first.roundToPx() }
  LaunchedEffect(art, online) { art.load(side, policy) }
  DisposableEffect(art) { onDispose { cards.left(memory.id, art) } }
  val source = remember { MutableInteractionSource() }
  // The player opens sharp: its first photo is on its way before the finger is up.
  LaunchedEffect(source, memory) { source.interactions.collect { if (it is PressInteraction.Press) stage.preload(memory) } }
  val label = listOfNotNull(
    tr(S.memory), text.title, text.sub, tr(S.memory_assets_count, "count" to memory.photos.size), if (text.saved) tr(S.saved) else null,
  ).joinToString(", ")
  Box(
    modifier.onGloballyPositioned { cards.placed(memory.id, art, it) }.testTag("memory:${memory.id}")
      .clickable(source, null, role = Role.Button, onClickLabel = tr(S.open), onClick = onOpen).semantics { contentDescription = label }
      .focusRing(source, RoundedCornerShape(CardRadius)).pressed(source, Press.Card),
  ) {
    Canvas(Modifier.fillMaxSize()) {
      if (cards.hidden != memory.id) drawIntoCanvas { art.draw(it.nativeCanvas, size.width, size.height, cards.radius) }
    }
  }
}
