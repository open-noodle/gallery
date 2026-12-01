package de.opennoodle.gallery.proto

import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private fun mix(a: Float, b: Float, f: Float) = a + (b - a) * f

private val longDate = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy")

@Composable
fun Viewer(api: Api, lib: Library, thumbs: Thumbs, start: Int, origin: RectF, grid: TimelineView, closed: () -> Unit) {
  val scope = rememberCoroutineScope()
  val haptics = LocalHapticFeedback.current
  val activity = LocalActivity.current as ComponentActivity
  val pager = rememberPagerState(start) { lib.size }
  val open = remember { Animatable(0f) } // 0 = in its grid cell, 1 = full screen
  val info = remember { Animatable(0f) } // 0 = photo only, 1 = details panel up
  val drag = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
  var cell by remember { mutableStateOf(origin) }
  var closing by remember { mutableStateOf(false) }
  var chrome by remember { mutableStateOf(true) }
  var zoomed by remember { mutableStateOf(false) }
  val corner = remember { grid.corner }

  LaunchedEffect(Unit) { open.animateTo(1f, spring(.82f, 380f)) }
  LaunchedEffect(pager.currentPage) {
    grid.hidden = pager.currentPage
    if (!closing && pager.currentPage != start) {
      grid.reveal(pager.currentPage)
      grid.rectOf(pager.currentPage)?.let { cell = it }
    }
  }
  DisposableEffect(Unit) {
    val ctl = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
    val was = ctl.isAppearanceLightStatusBars
    ctl.isAppearanceLightStatusBars = false
    onDispose {
      ctl.isAppearanceLightStatusBars = was
      activity.window.colorMode = ActivityInfo.COLOR_MODE_DEFAULT
    }
  }

  fun close() {
    if (closing) return
    closing = true
    scope.launch {
      launch { info.animateTo(0f, spring(1f, 500f)) }
      open.animateTo(0f, spring(.88f, 420f))
      closed()
    }
  }

  // System predictive back: the photo follows the finger towards its place in the grid.
  PredictiveBackHandler(!closing) { events ->
    val fromInfo = info.value > .5f
    try {
      events.collect { e -> if (fromInfo) info.snapTo(1f - .4f * e.progress) else open.snapTo(1f - .38f * e.progress) }
      if (fromInfo) info.animateTo(0f, spring(.9f, 400f)) else close()
    } catch (_: CancellationException) {
      scope.launch { open.animateTo(1f, spring(.8f, 400f)) }
      if (fromInfo) scope.launch { info.animateTo(1f, spring(.8f, 400f)) }
    }
  }

  BoxWithConstraints(Modifier.fillMaxSize()) {
    val w = constraints.maxWidth.toFloat()
    val h = constraints.maxHeight.toFloat()
    fun pull() = (max(0f, drag.value.y) / (h * .5f)).coerceIn(0f, 1f)

    // Backdrop is tinted by the photo itself.
    val backdrop = lerp(Color.Black, Color(lib.color[pager.currentPage]), .34f)
    Canvas(Modifier.fillMaxSize()) { drawRect(backdrop, alpha = (open.value * (1 - pull() * .85f)).coerceIn(0f, 1f)) }

    HorizontalPager(
      pager, Modifier.fillMaxSize(), pageSpacing = 16.dp, beyondViewportPageCount = 1,
      userScrollEnabled = !zoomed && info.value < .01f && !closing, key = { it },
    ) { page ->
      val current = page == pager.currentPage
      Page(
        api, lib, thumbs, page, current, w, h, cell, corner,
        openAt = { if (current) open.value else 1f },
        infoAt = { if (current) info.value else 0f },
        dragAt = { if (current) drag.value else Offset.Zero },
        pull = { if (current) pull() else 0f },
        onTap = { if (info.value > .5f) scope.launch { info.animateTo(0f, spring(.85f, 380f)) } else chrome = !chrome },
        onZoomed = { if (current) zoomed = it },
        onDrag = { d ->
          scope.launch {
            val up = drag.value == Offset.Zero && d.y < 0f
            if (info.value > 0f || up) info.snapTo((info.value - d.y / (h * .45f)).coerceIn(0f, 1f)) else drag.snapTo(drag.value + d)
          }
        },
        onDragEnd = { v ->
          scope.launch {
            when {
              info.value > 0f -> info.animateTo(if (v.y < -600 || (info.value > .35f && v.y < 600)) 1f else 0f, spring(.82f, 380f))
              drag.value.y > h * .12f || v.y > 1200 -> {
                haptics.performHapticFeedback(HapticFeedbackType.GestureEnd)
                close()
              }
              else -> drag.animateTo(Offset.Zero, spring(.75f, 420f))
            }
          }
        },
      )
    }

    AnimatedVisibility(chrome && !closing && drag.value == Offset.Zero && info.value < .4f, enter = fadeIn(), exit = fadeOut()) {
      Box(Modifier.fillMaxSize().graphicsLayer { alpha = open.value.coerceIn(0f, 1f) * (1 - info.value * 2).coerceIn(0f, 1f) }) {
        Row(
          Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(.55f), Color.Transparent)))
            .statusBarsPadding().padding(8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          val i = pager.currentPage
          IconButton({ close() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
          Column(Modifier.weight(1f).padding(start = 6.dp)) {
            Text(lib.date(i).format(longDate), color = Color.White, fontWeight = FontWeight.SemiBold)
            Text(
              listOfNotNull("%02d:%02d".format(lib.minute[i] / 60, lib.minute[i] % 60), lib.place[i]).joinToString(" · "),
              color = Color.White.copy(.75f), fontSize = 13.sp,
            )
          }
          IconButton({ scope.launch { info.animateTo(1f, spring(.78f, 340f)) } }) { Icon(Icons.Default.Info, "Details", tint = Color.White) }
        }
        Filmstrip(lib, thumbs, pager.currentPage, { pager.currentPageOffsetFraction }, Modifier.align(Alignment.BottomCenter)) { t ->
          haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
          scope.launch { pager.scrollToPage(t) }
        }
      }
    }

    val panel = with(LocalDensity.current) { (h * .5f).toDp() }
    val showDetails by remember { derivedStateOf { info.value > 0f } }
    if (showDetails) {
      Details(
        api, lib, pager.currentPage, panel,
        Modifier.align(Alignment.BottomCenter).graphicsLayer { translationY = (1 - info.value) * h * .55f },
      )
    }
  }
}

@Composable
private fun Page(
  api: Api, lib: Library, thumbs: Thumbs, i: Int, current: Boolean, w: Float, h: Float, cell: RectF, corner: Float,
  openAt: () -> Float, infoAt: () -> Float, dragAt: () -> Offset, pull: () -> Float,
  onTap: () -> Unit, onZoomed: (Boolean) -> Unit, onDrag: (Offset) -> Unit, onDragEnd: (Offset) -> Unit,
) {
  val scope = rememberCoroutineScope()
  val activity = LocalActivity.current as ComponentActivity
  var bmp by remember { mutableStateOf<Bitmap?>(thumbs.best(i)?.bitmap) }
  val scale = remember { Animatable(1f) }
  val pan = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
  val ratio = lib.ratio[i]
  val fitW = if (ratio > w / h) w else h * ratio
  val fitH = fitW / ratio
  // Gesture blocks outlive recompositions, so they call through to the latest lambdas.
  val tap by rememberUpdatedState(onTap)
  val zoomedNow by rememberUpdatedState(onZoomed)
  val dragBy by rememberUpdatedState(onDrag)
  val dragEnd by rememberUpdatedState(onDragEnd)

  suspend fun load(size: String, side: Int) =
    withContext(Dispatchers.IO) { runCatching { Thumbs.decode(api.bytes("/assets/${lib.id[i]}/thumbnail?size=$size"), side) }.getOrNull() }

  LaunchedEffect(i) { load("preview", 1440)?.let { bmp = it } }
  LaunchedEffect(current) {
    if (!current) {
      scale.snapTo(1f)
      pan.snapTo(Offset.Zero)
      return@LaunchedEffect
    }
    zoomedNow(false)
    if (lib.video[i]) return@LaunchedEffect
    delay(600)
    // Full resolution once the page rests: sharp zoom, and the gain map for HDR.
    load("fullsize", 3000)?.let { bmp = it }
  }
  LaunchedEffect(current, bmp) {
    if (!current || Build.VERSION.SDK_INT < 34) return@LaunchedEffect
    activity.window.colorMode = if (bmp?.hasGainmap() == true) ActivityInfo.COLOR_MODE_HDR else ActivityInfo.COLOR_MODE_DEFAULT
  }

  fun bound(o: Offset, s: Float): Offset {
    val mx = max(0f, (fitW * s - w) / 2)
    val my = max(0f, (fitH * s - h) / 2)
    return Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
  }

  val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG) }
  val src = remember { Rect() }
  val dst = remember { RectF() }
  val clip = remember { Path() }

  Box(
    Modifier.fillMaxSize()
      .pointerInput(i, w, h) {
        detectTapGestures(
          onTap = { tap() },
          onDoubleTap = { p ->
            val zoomOut = scale.value > 1.05f
            zoomedNow(!zoomOut)
            val s = if (zoomOut) 1f else max(2.5f, max(w / fitW, h / fitH))
            val target = if (zoomOut) Offset.Zero else bound(Offset((w / 2 - p.x) * (s - 1), (h / 2 - p.y) * (s - 1)), s)
            scope.launch { pan.animateTo(target, spring(.85f, 380f)) }
            scope.launch { scale.animateTo(s, spring(.85f, 380f)) }
          },
        )
      }
      .pointerInput(i, w, h) {
        awaitEachGesture {
          awaitFirstDown(requireUnconsumed = false)
          var mode = 0 // 1 = zoom and pan, 2 = vertical drag, 3 = leave it to the pager
          var total = Offset.Zero
          val vt = VelocityTracker()
          while (true) {
            val e = awaitPointerEvent()
            val down = e.changes.filter { it.pressed }
            if (down.isEmpty()) break
            if (mode != 2 && (down.size > 1 || scale.value > 1.01f)) mode = 1
            val d = e.calculatePan()
            total += d
            if (mode == 0 && total.getDistance() > viewConfiguration.touchSlop) mode = if (abs(total.y) > abs(total.x) * 1.2f) 2 else 3
            if (mode == 1) {
              val z = e.calculateZoom()
              val c = e.calculateCentroid(false).takeIf { it != Offset.Unspecified } ?: Offset(w / 2, h / 2)
              val s0 = scale.value
              val s1 = (s0 * z).coerceIn(.7f, 8f)
              val rel = c - Offset(w / 2, h / 2)
              val o = (pan.value - rel) * (s1 / s0) + rel + d
              scope.launch {
                scale.snapTo(s1)
                pan.snapTo(if (s1 > 1f) bound(o, s1) else o * .5f)
              }
              if (z != 1f) zoomedNow(s1 > 1.01f || down.size > 1)
              e.changes.forEach { if (it.positionChange() != Offset.Zero) it.consume() }
            } else if (mode == 2) {
              vt.addPosition(down.first().uptimeMillis, down.first().position)
              dragBy(d)
              e.changes.forEach { it.consume() }
            }
          }
          if (mode == 2) vt.calculateVelocity().let { dragEnd(Offset(it.x, it.y)) }
          if (mode == 1 && scale.value < 1.05f) {
            zoomedNow(false)
            scope.launch { scale.animateTo(1f, spring(.75f, 420f)) }
            scope.launch { pan.animateTo(Offset.Zero, spring(.75f, 420f)) }
          }
        }
      },
  ) {
    Canvas(Modifier.fillMaxSize()) {
      val b = bmp ?: thumbs.best(i)?.bitmap
      val p = openAt()
      val inf = infoAt()
      val d = dragAt()
      // Full-screen target, moved by zoom, details panel and dismiss drag...
      val halfW = if (ratio > w / (h * .5f)) w else h * .5f * ratio
      val fw = mix(fitW, halfW, inf) * scale.value * (1f - .3f * pull())
      val fh = fw / ratio
      val cx = w / 2 + pan.value.x + d.x
      val cy = mix(h, h * .5f, inf) / 2 + pan.value.y + d.y
      // ...then blended towards the square grid cell. The bitmap always covers the rect, so the crop opens up.
      dst.set(mix(cell.left, cx - fw / 2, p), mix(cell.top, cy - fh / 2, p), mix(cell.right, cx + fw / 2, p), mix(cell.bottom, cy + fh / 2, p))
      val rad = mix(corner, pull() * 28.dp.toPx(), p.coerceIn(0f, 1f))
      drawIntoCanvas { cv ->
        val n = cv.nativeCanvas
        val save = n.save()
        if (rad > .5f) {
          clip.rewind()
          clip.addRoundRect(dst, rad, rad, Path.Direction.CW)
          n.clipPath(clip)
        }
        if (b == null) {
          paint.color = lib.color[i]
          n.drawRect(dst, paint)
        } else {
          val k = max(dst.width() / b.width, dst.height() / b.height)
          val sw = dst.width() / k
          val sh = dst.height() / k
          src.set(
            ((b.width - sw) / 2).roundToInt(), ((b.height - sh) / 2).roundToInt(),
            ((b.width + sw) / 2).roundToInt(), ((b.height + sh) / 2).roundToInt(),
          )
          paint.alpha = 255
          n.drawBitmap(b, src, dst, paint)
        }
        n.restoreToCount(save)
      }
    }
    if (current && lib.video[i]) {
      Video(api, lib.id[i], fitW, fitH, { openAt() > .995f && infoAt() < .01f && dragAt() == Offset.Zero }, Modifier.align(Alignment.Center))
    }
  }
}

@Composable
private fun Video(api: Api, id: String, w: Float, h: Float, show: () -> Boolean, modifier: Modifier) {
  val activity = LocalActivity.current as ComponentActivity
  val player = remember {
    val http = DefaultHttpDataSource.Factory()
    api.header?.let { http.setDefaultRequestProperties(mapOf(it.first to it.second)) }
    ExoPlayer.Builder(activity).setMediaSourceFactory(DefaultMediaSourceFactory(http)).build().apply {
      setMediaItem(MediaItem.fromUri("${api.base}/assets/$id/video/playback"))
      repeatMode = Player.REPEAT_MODE_ONE
      prepare()
      playWhenReady = true
    }
  }
  DisposableEffect(Unit) { onDispose { player.release() } }
  val visible by remember { derivedStateOf { show() } }
  val d = LocalDensity.current
  if (visible) AndroidView({ SurfaceView(it).also(player::setVideoSurfaceView) }, modifier.size(with(d) { w.toDp() }, with(d) { h.toDp() }))
}

@Composable
private fun Filmstrip(lib: Library, thumbs: Thumbs, page: Int, frac: () -> Float, modifier: Modifier, go: (Int) -> Unit) {
  var tickle by remember { mutableIntStateOf(0) }
  LaunchedEffect(page) {
    thumbs.window(max(0, page - 30), page + 30)
    repeat(8) {
      delay(120)
      tickle++
    }
  }
  var acc by remember { mutableFloatStateOf(0f) }
  val now by rememberUpdatedState(page)
  Canvas(
    modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.55f))))
      .navigationBarsPadding().padding(bottom = 10.dp, top = 18.dp).height(54.dp)
      .pointerInput(lib) {
        detectHorizontalDragGestures(onDragStart = { acc = 0f }) { c, d ->
          c.consume()
          acc -= d
          val step = 30.dp.toPx()
          val n = (acc / step).toInt()
          if (n != 0) {
            acc -= n * step
            go((now + n).coerceIn(0, lib.size - 1))
          }
        }
      },
  ) {
    if (tickle < 0) return@Canvas // reading it here redraws the strip as thumbnails arrive
    val pos = page + frac()
    val base = 30.dp.toPx()
    val grow = 26.dp.toPx()
    val gap = 3.dp.toPx()
    val rr = 7.dp.toPx()
    fun width(k: Int) = base + grow * exp(-(k - pos) * (k - pos) * 2.2f)
    drawIntoCanvas { cv ->
      val c = cv.nativeCanvas
      var k = pos.roundToInt().coerceIn(0, lib.size - 1)
      var x = size.width / 2 - width(k) / 2 - (pos - k) * (base + gap)
      while (k > 0 && x > 0) {
        k--
        x -= width(k) + gap
      }
      while (x < size.width && k < lib.size) {
        val wd = width(k)
        val hgt = min(size.height, 44.dp.toPx() + 10.dp.toPx() * (wd - base) / grow)
        val y = (size.height - hgt) / 2
        thumbs.request(k, 0)
        val t = thumbs.best(k)
        if (t != null) {
          val save = c.save()
          val side = max(wd, hgt)
          val s = side / t.side
          c.translate(x + wd / 2 - side / 2, y + hgt / 2 - side / 2)
          c.scale(s, s)
          val ox = (side - wd) / 2 / s
          val oy = (side - hgt) / 2 / s
          t.paint.alpha = 255
          c.drawRoundRect(ox, oy, t.side - ox, t.side - oy, rr / s, rr / s, t.paint)
          c.restoreToCount(save)
        }
        x += wd + gap
        k++
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Details(api: Api, lib: Library, i: Int, height: Dp, modifier: Modifier) {
  var asset by remember(i) { mutableStateOf<JSONObject?>(null) }
  LaunchedEffect(i) { asset = runCatching { api.json("/assets/${lib.id[i]}") }.getOrNull() }
  Surface(
    modifier.fillMaxWidth().height(height), shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
    color = MaterialTheme.colorScheme.surfaceContainer,
  ) {
    Column(Modifier.padding(24.dp).navigationBarsPadding(), Arrangement.spacedBy(12.dp)) {
      Text(lib.date(i).format(longDate), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
      val x = asset?.optJSONObject("exifInfo")
      fun s(k: String) = x?.takeIf { !it.isNull(k) }?.optString(k)?.takeIf { it.isNotBlank() }
      s("description")?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        listOfNotNull(
          listOfNotNull(s("city"), s("country")).joinToString(", ").ifBlank { null },
          listOfNotNull(s("make"), s("model")).joinToString(" ").ifBlank { null },
          s("lensModel"), s("fNumber")?.let { "ƒ/$it" }, s("exposureTime")?.let { "$it s" }, s("iso")?.let { "ISO $it" },
          s("exifImageWidth")?.let { "$it × ${s("exifImageHeight")}" },
        ).forEach {
          Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
            Text(it, Modifier.padding(horizontal = 14.dp, vertical = 9.dp), fontWeight = FontWeight.Medium)
          }
        }
      }
    }
  }
}
