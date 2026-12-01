package de.opennoodle.gallery.proto

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A run of photos: one month, or one year. `end` is exclusive. */
class Period(val start: Int, val end: Int, val month: Int) {
  val count get() = end - start
  val year get() = month / 12
  val monthName: String get() = Month.of(month % 12 + 1).getDisplayName(TextStyle.FULL, Locale.getDefault())
  operator fun contains(i: Int) = i in start until end
}

class Periods(val lib: Library) {
  val months = runs { lib.month[it] }
  val years = runs { lib.month[it] / 12 }

  private fun runs(key: (Int) -> Int): List<Period> {
    val out = ArrayList<Period>()
    var s = 0
    for (i in 1..lib.size) {
      if (i == lib.size || key(i) != key(s)) {
        out.add(Period(s, i, lib.month[s]))
        s = i
      }
    }
    return out
  }

  private val picks = HashMap<Triple<Int, Int, Int>, List<Int>>()
  private val where = HashMap<Long, String>()

  /** The most colourful photo of each of n equal slices, so a card shows the whole period and not its first burst. */
  fun highlights(p: Period, n: Int): List<Int> = picks.getOrPut(Triple(p.start, p.end, n)) {
    val hsv = FloatArray(3)
    val c = min(n, p.count)
    (0 until c).map { k ->
      val a = p.start + p.count * k / c
      val b = max(a + 1, p.start + p.count * (k + 1) / c)
      val step = max(1, (b - a) / 40)
      (a until b step step).maxBy {
        AndroidColor.colorToHSV(lib.color[it], hsv)
        val bright = 1 - kotlin.math.abs(hsv[2] - .6f)
        hsv[1] + bright * .6f + (if (lib.ratio[it] > 1f) .25f else 0f) - (if (lib.video[it]) .6f else 0f)
      }
    }.distinct()
  }

  fun places(p: Period): String = where.getOrPut(p.start * 100_000L + p.count) {
    val n = HashMap<String, Int>()
    for (i in p.start until p.end step max(1, p.count / 400)) lib.place[i]?.let { n[it] = (n[it] ?: 0) + 1 }
    n.entries.sortedByDescending { it.value }.take(2).joinToString(" · ") { it.key }
  }
}

/** Cover images, independent of the grid's viewport-driven loader. */
class Covers(private val api: Api, private val lib: Library) {
  private val cache = object : LruCache<String, Bitmap>(96 shl 10) {
    override fun sizeOf(key: String, value: Bitmap) = value.width * value.height * 4 / 1024
  }

  fun peek(i: Int, big: Boolean): Bitmap? = cache.get(key(i, big))

  private fun key(i: Int, big: Boolean) = lib.id[i] + big

  suspend fun load(i: Int, big: Boolean): Bitmap? = peek(i, big) ?: withContext(Dispatchers.IO) {
    runCatching { Thumbs.decode(api.bytes("/assets/${lib.id[i]}/thumbnail?size=${if (big) "preview" else "thumbnail"}"), if (big) 760 else 320) }
      .getOrNull()?.also { cache.put(key(i, big), it) }
  }

  suspend fun hash(i: Int): Bitmap? = withContext(Dispatchers.Default) { lib.hash[i]?.let(ThumbHash::decode) }
}

@Composable
private fun Cover(covers: Covers, lib: Library, i: Int, big: Boolean, modifier: Modifier) {
  var bmp by remember(i) { mutableStateOf(covers.peek(i, big)) }
  // The same photo in the other size, when it is loaded, beats a blur.
  var hash by remember(i) { mutableStateOf(covers.peek(i, !big)) }
  val fade = remember(i) { Animatable(if (bmp == null) 0f else 1f) }
  LaunchedEffect(i) {
    if (bmp != null) return@LaunchedEffect
    if (hash == null) hash = covers.hash(i)
    bmp = covers.load(i, big)
    fade.animateTo(1f, tween(220))
  }
  val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
  val src = remember { Rect() }
  val dst = remember { RectF() }
  Canvas(modifier) {
    drawRect(Color(lib.color[i]))
    drawIntoCanvas { cv ->
      dst.set(0f, 0f, size.width, size.height)
      fun draw(b: Bitmap, alpha: Float) {
        val k = max(size.width / b.width, size.height / b.height)
        val sw = size.width / k
        val sh = size.height / k
        src.set(((b.width - sw) / 2).roundToInt(), ((b.height - sh) / 2).roundToInt(), ((b.width + sw) / 2).roundToInt(), ((b.height + sh) / 2).roundToInt())
        paint.alpha = (255 * alpha).toInt()
        cv.nativeCanvas.drawBitmap(b, src, dst, paint)
      }
      if (fade.value < 1f) hash?.let { draw(it, 1f) }
      bmp?.let { draw(it, fade.value) }
    }
  }
}

/** Caption colour taken from the photo, dark enough for white text. */
private fun shade(c: Int): Color {
  val hsv = FloatArray(3)
  AndroidColor.colorToHSV(c, hsv)
  hsv[2] = min(hsv[2], .2f)
  return Color(AndroidColor.HSVToColor(hsv))
}

@Composable
private fun photos(n: Int) = if (n == 1) "1 photo" else "%,d photos".format(n)

/** Reports the period under the header, but keeps a finer position that already lies inside it. */
@Composable
private fun TrackTop(state: LazyGridState, active: Boolean, index: () -> Int, at: (Int) -> Period?, anchor: () -> Int, onTop: (Int) -> Unit) {
  val now by rememberUpdatedState(anchor)
  val report by rememberUpdatedState(onTop)
  LaunchedEffect(state, active) {
    if (!active) return@LaunchedEffect
    // A layer re-entered mid-transition still has its old position.
    val first = state.layoutInfo.visibleItemsInfo.firstOrNull { it.offset.y + it.size.height / 2 > 0 && at(it.index) != null }?.let { at(it.index) }
    if (first == null || now() !in first) state.scrollToItem(index())
    snapshotFlow { state.layoutInfo.visibleItemsInfo.firstOrNull { it.offset.y + it.size.height / 2 > 0 && at(it.index) != null }?.index }
      .collect { k -> k?.let(at)?.let { p -> if (now() !in p) report(p.start) } }
  }
}

/** Squeezes while held; hands the card's centre to the caller so the next view can grow out of it. */
@Composable
private fun pressable(label: String, onTap: (Offset) -> Unit): Modifier {
  val source = remember { MutableInteractionSource() }
  val down by source.collectIsPressedAsState()
  val s by animateFloatAsState(if (down) .965f else 1f, spring(.6f, 600f), label = "press")
  val center = remember { arrayOf(Offset.Zero) }
  return Modifier
    .onGloballyPositioned { center[0] = it.boundsInRoot().center }
    .graphicsLayer {
      scaleX = s
      scaleY = s
    }
    .semantics { contentDescription = label }
    .clickable(source, null) { onTap(center[0]) }
}

/** Pinch changes how many cards share a row, the same way round as in All: together for more, apart for bigger. */
@Composable
private fun pinchable(state: LazyGridState, cols: Int, most: Int, set: (Int) -> Unit): Modifier {
  val now by rememberUpdatedState(cols)
  val limit by rememberUpdatedState(most)
  val apply by rememberUpdatedState(set)
  val haptics = LocalHapticFeedback.current
  val scope = rememberCoroutineScope()
  val jump = remember { Animatable(1f) }
  val pull = remember { Animatable(1f) }
  var origin by remember { mutableStateOf(Offset.Zero) }
  return Modifier.pointerInput(Unit) {
    awaitEachGesture {
      awaitFirstDown(false, PointerEventPass.Initial)
      var g = 1f
      var pinching = false
      do {
        val e = awaitPointerEvent(PointerEventPass.Initial)
        if (e.changes.count { it.pressed && it.previousPressed } >= 2) {
          pinching = true
          g *= e.calculateZoom()
          e.calculateCentroid().let { if (it != Offset.Unspecified) origin = it }
          val from = now
          val to = if (g < .8f && from < limit) from + 1 else if (g > 1.25f && from > 1) from - 1 else from
          if (to != from) {
            // Hold the card under the fingers in place, and continue from the size it has on screen right now.
            val y = origin.y + state.layoutInfo.viewportStartOffset
            val hit = state.layoutInfo.visibleItemsInfo.firstOrNull {
              y >= it.offset.y && y < it.offset.y + it.size.height && origin.x >= it.offset.x && origin.x < it.offset.x + it.size.width
            } ?: state.layoutInfo.visibleItemsInfo.firstOrNull { y < it.offset.y + it.size.height }
            hit?.let { state.requestScrollToItem(it.index, -it.offset.y) }
            val size = (jump.value * pull.value * to / from).coerceIn(.6f, 1.7f)
            apply(to)
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            g = 1f
            scope.launch {
              jump.snapTo(size)
              jump.animateTo(1f, spring(.82f, 320f))
            }
          }
          val d = 1 + (g.coerceIn(.7f, 1.4f) - 1) * .45f
          scope.launch { pull.snapTo(d) }
        }
        if (pinching) e.changes.forEach { it.consume() }
      } while (e.changes.any { it.pressed })
      if (pinching) scope.launch { pull.animateTo(1f, spring(.7f, 400f)) }
    }
  }.graphicsLayer {
    scaleX = jump.value * pull.value
    scaleY = scaleX
    if (size.width > 0f) transformOrigin = TransformOrigin(origin.x / size.width, origin.y / size.height)
  }
}

private val Gap = 12.dp

private fun mostColumns(width: Dp) = (width / 172.dp).toInt().coerceAtLeast(2)

private fun cardWidth(width: Dp, cols: Int) = (width - Gap * (cols - 1)) / cols

// ---- Years -----------------------------------------------------------------------------------------

@Composable
fun YearsView(
  periods: Periods, covers: Covers, columns: MutableIntState, anchor: () -> Int, active: Boolean, pad: PaddingValues, onTop: (Int) -> Unit, open: (Int, Offset) -> Unit,
) {
  val years = periods.years
  val index = { years.indexOfFirst { anchor() in it }.coerceAtLeast(0) }
  val state = rememberLazyGridState(remember { index() })
  TrackTop(state, active, index, { years.getOrNull(it) }, anchor, onTop)
  BoxWithConstraints {
    val width = maxWidth - 24.dp
    val most = mostColumns(width)
    val cols = (if (columns.intValue == 0) (width / 360.dp).toInt() else columns.intValue).coerceIn(1, most)
    LazyVerticalGrid(
      GridCells.Fixed(cols),
      Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).then(pinchable(state, cols, most) { columns.intValue = it }), state, pad,
      verticalArrangement = Arrangement.spacedBy(Gap), horizontalArrangement = Arrangement.spacedBy(Gap),
    ) {
      itemsIndexed(years, key = { _, y -> y.start }) { k, y ->
        Box(Modifier.animateItem()) { YearCard(periods, covers, y, state, k, cardWidth(width, cols), open) }
      }
    }
  }
}

@Composable
private fun YearCard(periods: Periods, covers: Covers, y: Period, state: LazyGridState, k: Int, width: Dp, open: (Int, Offset) -> Unit) {
  val lib = periods.lib
  val cover = remember(y) { periods.highlights(y, 1).first() }
  val months = remember(y) { periods.months.filter { it.year == y.year } }
  val dark = remember(y) { shade(lib.color[cover]) }
  val small = width < 280.dp
  val height = when {
    small -> 190.dp
    width > 620.dp -> 340.dp
    else -> 290.dp
  }
  Box(
    Modifier.fillMaxWidth().height(height)
      .then(pressable("${y.year}, ${photos(y.count)}, show months") { open(y.start, it) }).clip(RoundedCornerShape(if (small) 24.dp else 32.dp)),
  ) {
    // The cover drifts more slowly than the card.
    Cover(
      covers, lib, cover, true,
      Modifier.fillMaxSize().graphicsLayer {
        val info = state.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == k }
        val mid = (info.viewportEndOffset - info.viewportStartOffset) / 2f
        val f = if (item == null) 0f else ((item.offset.y + item.size.height / 2f + info.viewportStartOffset * -1 - mid) / mid).coerceIn(-1f, 1f)
        scaleX = 1.22f
        scaleY = 1.22f
        translationY = -f * size.height * .1f
      },
    )
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(.25f to Color.Transparent, .68f to dark.copy(alpha = .72f), 1f to dark)))
    val side = if (small) 16.dp else 22.dp
    Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = side, end = side, bottom = 14.dp)) {
      val big = if (small) 36.sp else 60.sp
      Text("${y.year}", color = Color.White, fontSize = big, lineHeight = big, fontWeight = FontWeight.Bold, letterSpacing = (-1.5).sp)
      Text(
        if (small) photos(y.count) else listOf(photos(y.count), periods.places(y)).filter { it.isNotEmpty() }.joinToString("  ·  "),
        color = Color.White.copy(.85f), fontWeight = FontWeight.Medium, fontSize = if (small) 13.sp else 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
      )
      if (!small) Rhythm(periods, months, open)
    }
  }
}

/** The shape of the year: one bar per month, as tall as it was busy, in that month's colour. Tap a bar to go there. */
@Composable
private fun Rhythm(periods: Periods, months: List<Period>, open: (Int, Offset) -> Unit) {
  val haptics = LocalHapticFeedback.current
  val most = months.maxOf { it.count }.toFloat()
  val grow = remember { Animatable(0f) }
  LaunchedEffect(Unit) { grow.animateTo(1f, spring(.6f, 140f)) }
  val bars = remember(months) {
    (0 until 12).map { m ->
      val p = months.firstOrNull { it.month % 12 == m }
      p to (p?.let { vivid(periods.lib.color[periods.highlights(it, 1).first()]) } ?: Color.White)
    }
  }
  val density = LocalDensity.current
  val ink = remember(density) {
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
      textAlign = Paint.Align.CENTER
      textSize = with(density) { 11.sp.toPx() }
      typeface = android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, 600, false)
      color = AndroidColor.WHITE
    }
  }
  val origin = remember { arrayOf(Offset.Zero) }
  // One canvas for all twelve bars: a card used to cost 24 layout nodes here.
  Canvas(
    Modifier.fillMaxWidth().padding(top = 8.dp).height(64.dp)
      .onGloballyPositioned { origin[0] = it.boundsInRoot().topLeft }
      .semantics {
        customActions = bars.mapNotNull { (p, _) ->
          p?.let {
            CustomAccessibilityAction("${it.monthName} ${it.year}, ${it.count}") {
              open(it.start, origin[0])
              true
            }
          }
        }
      }
      .pointerInput(bars) {
        detectTapGestures { at ->
          val m = (at.x / size.width * 12).toInt().coerceIn(0, 11)
          bars[m].first?.let {
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            open(it.start, origin[0] + at)
          }
        }
      },
  ) {
    val step = size.width / 12
    val w = min(step - 4.dp.toPx(), 22.dp.toPx())
    val foot = size.height - 18.dp.toPx()
    bars.forEachIndexed { m, (p, color) ->
      val share = if (p == null) 0f else sqrt(p.count / most)
      val bh = max(4.dp.toPx(), foot * share * grow.value)
      val cx = step * (m + .5f)
      drawRoundRect(
        color.copy(alpha = if (p == null) .22f else 1f), Offset(cx - w / 2, foot - bh),
        androidx.compose.ui.geometry.Size(w, bh), androidx.compose.ui.geometry.CornerRadius(min(w / 2, 7.dp.toPx())),
      )
      ink.alpha = if (p == null) 102 else 217
      drawIntoCanvas { it.nativeCanvas.drawText(initials[m], cx, size.height - 4.dp.toPx(), ink) }
    }
  }
}

private val initials = (1..12).map { Month.of(it).getDisplayName(TextStyle.NARROW, Locale.getDefault()) }

private fun vivid(c: Int): Color {
  val hsv = FloatArray(3)
  AndroidColor.colorToHSV(c, hsv)
  hsv[1] = (hsv[1] * 1.2f).coerceAtMost(.7f)
  hsv[2] = hsv[2].coerceIn(.8f, .97f)
  return Color(AndroidColor.HSVToColor(hsv))
}

// ---- Months ----------------------------------------------------------------------------------------

private class Row2(val year: Period?, val month: Period?)

@Composable
fun MonthsView(periods: Periods, covers: Covers, columns: MutableIntState, anchor: () -> Int, active: Boolean, pad: PaddingValues, onTop: (Int) -> Unit, open: (Int, Offset) -> Unit) {
  val rows = remember(periods) {
    val out = ArrayList<Row2>()
    val years = periods.years.associateBy { it.year }
    var last = -1
    for (m in periods.months) {
      if (m.year != last) {
        last = m.year
        out.add(Row2(years[m.year], null))
      }
      out.add(Row2(null, m))
    }
    out
  }
  // Opening on a year's first month also shows that year's heading.
  val index = { rows.indexOfFirst { it.month?.contains(anchor()) == true }.let { if (it > 0 && rows[it - 1].year != null) it - 1 else max(0, it) } }
  val state = rememberLazyGridState(remember { index() })
  TrackTop(state, active, index, { rows.getOrNull(it)?.month }, anchor, onTop)
  // One month per row until you pinch. A wider card shows more of its month.
  BoxWithConstraints {
    val width = maxWidth - 24.dp
    val most = mostColumns(width)
    val cols = columns.intValue.coerceIn(1, most)
    LazyVerticalGrid(
      GridCells.Fixed(cols),
      Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).then(pinchable(state, cols, most) { columns.intValue = it }), state, pad,
      verticalArrangement = Arrangement.spacedBy(Gap), horizontalArrangement = Arrangement.spacedBy(Gap),
    ) {
      itemsIndexed(
        rows, key = { _, r -> if (r.year != null) "y${r.year.start}" else "m${r.month!!.start}" },
        span = { _, r -> GridItemSpan(if (r.year != null) maxLineSpan else 1) },
        contentType = { _, r -> r.year != null },
      ) { _, r ->
        if (r.year != null) {
          Row(Modifier.animateItem().padding(start = 6.dp, top = 18.dp, bottom = 2.dp)) {
            Text("${r.year.year}", Modifier.alignByBaseline(), fontSize = 40.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1).sp)
            Text(photos(r.year.count), Modifier.alignByBaseline().padding(start = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
        } else {
          Box(Modifier.animateItem()) { MonthCard(periods, covers, r.month!!, cardWidth(width, cols), open) }
        }
      }
    }
  }
}

/** Every card in a given density has the same height, and its name in the same place. */
@Composable
private fun MonthCard(periods: Periods, covers: Covers, m: Period, width: Dp, open: (Int, Offset) -> Unit) {
  val lib = periods.lib
  val small = width < 280.dp
  val wide = width >= 560.dp
  val most = if (wide) ((width - 300.dp) / 156.dp).toInt().coerceIn(2, 7) else 1
  val tiles = if (wide) 1 + most + (most + 1) / 2 else when {
    small -> 1
    m.count >= 24 -> 4
    m.count >= 8 -> 3
    m.count >= 2 -> 2
    else -> 1
  }
  val picks = remember(m, tiles) { periods.highlights(m, tiles) }
  val rest = picks.drop(1)
  val used = min(most, rest.size)
  val dark = remember(m) { shade(lib.color[picks[0]]) }
  // Photos widen to fill the row. Only when that would crop them to a ribbon does the rest become the days panel.
  val photosWide = (460.dp * (1 + used)).let { if (wide && width - it >= 220.dp) it else width }
  val lead = when {
    rest.isEmpty() -> photosWide
    wide -> maxOf(300.dp, photosWide / (1 + used))
    else -> width / 2
  }
  Box(
    Modifier.fillMaxWidth().height(if (small) 150.dp else 208.dp)
      .then(pressable("${m.monthName} ${m.year}, ${photos(m.count)}, show days") { open(m.start, it) })
      .clip(RoundedCornerShape(if (small) 24.dp else 28.dp)).background(dark),
  ) {
    Row(Modifier.width(photosWide).fillMaxHeight(), Arrangement.spacedBy(3.dp)) {
      Box(Modifier.width(lead).fillMaxHeight()) {
        Cover(covers, lib, picks[0], true, Modifier.fillMaxSize().clipToBounds())
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(.35f to Color.Transparent, 1f to dark.copy(alpha = .94f))))
      }
      if (!wide) {
        if (rest.isNotEmpty()) Column(Modifier.weight(1f).fillMaxHeight(), Arrangement.spacedBy(3.dp)) {
          Cover(covers, lib, rest[0], false, Modifier.fillMaxWidth().weight(1.2f).clipToBounds())
          if (rest.size > 1) Row(Modifier.fillMaxWidth().weight(1f), Arrangement.spacedBy(3.dp)) {
            for (i in rest.drop(1)) Cover(covers, lib, i, false, Modifier.weight(1f).fillMaxHeight().clipToBounds())
          }
        }
      } else {
        // Every other column is split when there are photos for it.
        var spare = rest.size - used
        var at = 0
        for (k in 0 until used) {
          val split = k % 2 == 0 && spare > 0
          if (split) spare--
          Column(Modifier.weight(1f).fillMaxHeight(), Arrangement.spacedBy(3.dp)) {
            repeat(if (split) 2 else 1) {
              Cover(covers, lib, rest[at++], (photosWide - lead) / used > 240.dp, Modifier.fillMaxWidth().weight(if (split && (k % 4 == 0) == (it == 0)) 1.3f else 1f).clipToBounds())
            }
          }
        }
      }
    }
    if (photosWide < width) {
      Box(Modifier.offset(x = photosWide - 150.dp).width(151.dp).fillMaxHeight().background(Brush.horizontalGradient(0f to dark.copy(alpha = 0f), 1f to dark)))
      Days(lib, m, Modifier.align(Alignment.CenterEnd).width(width - photosWide).fillMaxHeight(), open)
    }
    Column(Modifier.align(Alignment.BottomStart).widthIn(max = lead).padding(if (small) 14.dp else 18.dp)) {
      Text(
        m.monthName, color = Color.White, fontSize = if (small) 21.sp else 28.sp, lineHeight = if (small) 25.sp else 32.sp,
        fontWeight = FontWeight.Bold, letterSpacing = (-.5).sp, maxLines = 1,
      )
      Text(photos(m.count), color = Color.White.copy(.9f), fontWeight = FontWeight.Medium, fontSize = if (small) 13.sp else 14.sp)
      if (!small) periods.places(m).takeIf { it.isNotEmpty() }?.let {
        Text(it, color = Color.White.copy(.7f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
  }
}

/** The month as a line of days, like the months in a year card: a bar where there are photos, a dot where not. */
@Composable
private fun Days(lib: Library, m: Period, modifier: Modifier, open: (Int, Offset) -> Unit) {
  val haptics = LocalHapticFeedback.current
  val n = remember(m) { java.time.YearMonth.of(m.year, m.month % 12 + 1).lengthOfMonth() }
  val first = remember(m) { IntArray(n + 1) { -1 } }
  val count = remember(m) {
    IntArray(n + 1).also { c ->
      for (i in m.start until m.end) {
        val d = lib.date(i).dayOfMonth
        if (first[d] < 0) first[d] = i
        c[d]++
      }
    }
  }
  val most = remember(m) { count.max().toFloat() }
  val density = LocalDensity.current
  val ink = remember(density) {
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
      textAlign = Paint.Align.CENTER
      textSize = with(density) { 12.sp.toPx() }
      typeface = android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, 600, false)
      color = AndroidColor.WHITE
    }
  }
  val origin = remember { arrayOf(Offset.Zero) }
  Canvas(
    modifier.padding(start = 20.dp, end = 28.dp, top = 40.dp, bottom = 22.dp)
      .onGloballyPositioned { origin[0] = it.boundsInRoot().topLeft }
      .pointerInput(m) {
        detectTapGestures { at ->
          // A single day is a narrow target, so a tap takes the nearest day that has photos.
          val d = (at.x / size.width * n).toInt() + 1
          (1..n).filter { first[it] >= 0 }.minByOrNull { kotlin.math.abs(it - d) }?.let {
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            open(first[it], origin[0] + at)
          }
        }
      },
  ) {
    val step = size.width / n
    val w = min(step * .62f, 14.dp.toPx())
    val foot = size.height - 24.dp.toPx()
    for (d in 1..n) {
      val cx = step * (d - .5f)
      val on = count[d] > 0
      val h = if (on) foot * (.45f + .55f * sqrt(count[d] / most)) else w
      drawRoundRect(
        if (on) vivid(lib.color[first[d]]) else Color.White.copy(.16f), Offset(cx - w / 2, foot - h),
        androidx.compose.ui.geometry.Size(w, h), androidx.compose.ui.geometry.CornerRadius(w / 2),
      )
      // Days with photos are always labelled; weeks fill in where that leaves room.
      val near = (1..n).any { count[it] > 0 && it != d && kotlin.math.abs(it - d) * step < 34.dp.toPx() }
      if (on && ((1 until d).none { count[it] > 0 && (d - it) * step < 22.dp.toPx() }) || (d % 7 == 1 && !on && !near)) {
        ink.alpha = if (on) 235 else 110
        drawIntoCanvas { it.nativeCanvas.drawText("$d", cx, size.height - 4.dp.toPx(), ink) }
      }
    }
  }
}
