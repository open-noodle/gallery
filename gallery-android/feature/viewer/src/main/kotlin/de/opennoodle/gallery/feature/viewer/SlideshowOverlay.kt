package de.opennoodle.gallery.feature.viewer

import android.graphics.Bitmap
import androidx.core.graphics.scale
import android.view.TextureView
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.CastShown
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.SlideshowLook
import de.opennoodle.gallery.core.api.SlideshowSettings
import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.LocalBackDepth
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.Sheet
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The slideshow of [stage], over everything, or nothing (`slideshow.page.dart`): one photo after another for its time, slowly
 * zooming and cross-fading, a video to its end. A tap shows the controls, which hide by themselves while it plays. [onCovers]: it
 * hides the whole screen.
 */
@Composable
fun SlideshowOverlay(stage: ViewerStage, onCovers: (Boolean) -> Unit, modifier: Modifier = Modifier) {
  val playing by remember(stage) { derivedStateOf { stage.show != null } }
  if (!playing) {
    LaunchedEffect(Unit) { onCovers(false) }
    return
  }
  // Above the viewer it may have come from, whose back it takes first.
  CompositionLocalProvider(LocalBackDepth provides LocalBackDepth.current + OVER_VIEWER) {
    key(stage.showVisit) {
      val open = remember { stage.show }
      if (open != null) Show(stage, open, onCovers, modifier)
    }
  }
}

/** What the screen shows of the clock; read while drawing, so that the time passing draws without composing. */
@Stable
internal class ShowState(start: Int, paused: Boolean) {
  var current by mutableIntStateOf(start)
  var progress by mutableFloatStateOf(0f)
  var zoomOut by mutableStateOf(false)
  var paused by mutableStateOf(paused)
  var ended by mutableStateOf(false)
  var controls by mutableStateOf(false)

  /** The slide that fades out over the new one, with the zoom it ended at. */
  var leaving by mutableStateOf<Pair<Bitmap, Float>?>(null)
  val fade = Animatable(1f)

  /** Each slide's picture as it was last drawn, for its fading. */
  val drawn = HashMap<RowKey, Bitmap>()

  /** The video of the current slide, while one plays. */
  var clip: Clip? = null
  var clipRow: RowKey? = null
  var clipEnded by mutableStateOf(false)
  var interacted by mutableLongStateOf(0L)

  /** The clock is told that the video came to its end. */
  var onVideoEnd: () -> Unit = {}

  /** The clock is told that another app stopped the video. */
  var onVideoInterrupted: () -> Unit = {}

  /** A slide's own picture, drawn no more: it goes unless it is still fading out. */
  fun release(go: Bitmap?) {
    if (go != null && go !== leaving?.first && go !in drawn.values) go.recycle()
  }
}

@Composable
private fun Show(stage: ViewerStage, open: OpenShow, onCovers: (Boolean) -> Unit, modifier: Modifier) {
  val scope = rememberCoroutineScope()
  val visit = stage.showVisit
  val session = remember { stage.openSource(open.scope)?.let { ViewerSession(it, scope) } }
  if (session == null) {
    LaunchedEffect(Unit) { stage.showEnded(visit) }
    return
  }
  DisposableEffect(session) { onDispose { session.source.close() } }
  LaunchedEffect(session) { session.follow() }
  val viewerSettings by stage.settings.collectAsStateWithLifecycle()
  val settings = viewerSettings.slideshow
  val snapshot = session.snapshot
  // A list that is still being read is waited for; one that is empty, or has nothing to show, ends it.
  if (snapshot == null) {
    LaunchedEffect(session.failed) { if (session.failed) stage.showEnded(visit) }
    Black(modifier)
    return
  }
  val order = remember(settings.order, settings.repeat) { SlideOrder(settings.order, settings.repeat, open.seed, open.round) }
  val skip = remember(snapshot, settings.playVideos) { skipOf(snapshot, settings) }
  val start = remember { order.first(open.row?.let { snapshot.positionOf(it) }?.takeIf { it >= 0 } ?: 0, snapshot.size, skip) }
  if (start == null) {
    LaunchedEffect(Unit) { stage.showEnded(visit) }
    return
  }
  val pager = rememberPagerState(start) { session.snapshot?.size ?: 0 }
  val ui = remember { ShowState(start, open.paused) }
  ShowContent(stage, session, settings, order, skip, pager, ui, open, onCovers, modifier)
}

private fun skipOf(snapshot: IndexSnapshot, settings: SlideshowSettings): (Int) -> Boolean =
  if (settings.playVideos) ({ false }) else ({ snapshot.flags.getOrNull(it)?.let { flags -> flags and TileFlags.VIDEO != 0 } == true })

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShowContent(
  stage: ViewerStage,
  session: ViewerSession,
  settings: SlideshowSettings,
  order: SlideOrder,
  skip: (Int) -> Boolean,
  pager: PagerState,
  ui: ShowState,
  open: OpenShow,
  onCovers: (Boolean) -> Unit,
  modifier: Modifier,
) {
  val scope = rememberCoroutineScope()
  val policy = LocalMotionPolicy.current
  val visit = stage.showVisit
  val strings = LocalStrings.current
  val context = LocalContext.current
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val currentOrder by rememberUpdatedState(order)
  val currentSkip by rememberUpdatedState(skip)
  val casting = stage.casting
  val cast by casting.state.collectAsStateWithLifecycle()
  var settingsOpen by remember { mutableStateOf(false) }

  val host = remember {
    object : SlideHost {
      lateinit var clock: SlideClock
      override fun nextAfter(index: Int): Int? = session.snapshot?.let { currentOrder.next(index, it.size, currentSkip) }
      override fun videoPosition(index: Int): Long? = ui.clip?.takeIf { ui.clipRow == session.snapshot?.keyOrNull(index) }?.position
      override fun isVideoEnded(index: Int): Boolean = ui.clipEnded && ui.clipRow == session.snapshot?.keyOrNull(index)
      override fun playing(index: Int, on: Boolean) {
        if (ui.clipRow == session.snapshot?.keyOrNull(index)) ui.clip?.play(on)
      }

      override fun show(index: Int, from: Int) {
        val list = session.snapshot ?: return
        if (index != from) {
          val leaving = list.keyOrNull(from)?.let { ui.drawn[it] }
          if (leaving != null) {
            ui.leaving = leaving to slideZoom(1f, ui.zoomOut, policy.reduced)
            scope.launch {
              ui.fade.snapTo(1f)
              policy.fading { ui.fade.animateTo(0f, policy.fade(Duration.Burst)) }
              ui.leaving = null
              // Its slide may have gone meanwhile, and left the picture to the fade.
              ui.release(leaving)
            }
          }
          scope.launch { pager.scrollToPage(index) }
        }
        clock.shown(index)
        sync()
      }

      fun sync() {
        ui.current = clock.current
        ui.progress = clock.progress
        ui.zoomOut = clock.zoomOut
        ui.paused = clock.paused
        ui.ended = clock.ended
        stage.showMoved(session.snapshot?.keyOrNull(clock.current), currentOrder.round, clock.paused)
      }
    }
  }
  val clock = remember {
    SlideClock(settings.slideSeconds * 1_000L, ui.current, host).also { made ->
      host.clock = made
      made.begin()
      if (open.paused) made.pause()
      host.sync()
    }
  }
  ui.onVideoEnd = {
    clock.videoEnded()
    host.sync()
  }
  // Another app took the sound: the slideshow stops with the video, or its clock would move on from a video that stands.
  ui.onVideoInterrupted = {
    clock.pause()
    host.sync()
  }
  // A new time, order or choice of videos goes on from where it is.
  LaunchedEffect(settings.slideSeconds) { clock.slideMs = settings.slideSeconds * 1_000L }
  LaunchedEffect(order, skip) {
    clock.recalculate()
    host.sync()
  }
  // The list moved under it: it follows its slide; with nothing left to show it ends (`asset_viewer.page.dart` does the same).
  val snapshot = session.snapshot ?: return
  LaunchedEffect(snapshot) {
    val row = stage.show?.row
    val at = row?.let { snapshot.positionOf(it) } ?: -1
    when {
      snapshot.size == 0 -> stage.showEnded(visit)
      at >= 0 -> {
        clock.moved(at)
        if (pager.currentPage != at) pager.scrollToPage(at)
        clock.recalculate()
        host.sync()
      }
      else -> {
        val instead = order.first(ui.current.coerceIn(0, snapshot.size - 1), snapshot.size, skip)
        if (instead == null) stage.showEnded(visit) else host.show(instead, instead)
      }
    }
  }
  // The clock runs with the frames, and stands while the app is not seen.
  LaunchedEffect(clock) {
    var last = withFrameMillis { it }
    while (true) {
      withFrameMillis { now ->
        val before = clock.current
        clock.tick(frameStep(last, now))
        last = now
        ui.progress = clock.progress
        if (clock.current == before && clock.ended != ui.ended) host.sync()
      }
    }
  }
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  DisposableEffect(lifecycle) {
    var resume = false
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_STOP -> if (!clock.paused) {
          resume = true
          clock.pause()
          host.sync()
        }
        // As the viewer's video: not once the locked folder closed.
        Lifecycle.Event.ON_START -> if (resume && stage.mayOpen(open.scope)) {
          resume = false
          clock.resume()
          host.sync()
        }
        else -> Unit
      }
    }
    lifecycle.addObserver(observer)
    onDispose { lifecycle.removeObserver(observer) }
  }
  // A swipe shows another slide, whose time begins.
  LaunchedEffect(pager.settledPage) {
    if (pager.settledPage != clock.current && pager.settledPage in 0 until snapshot.size) {
      clock.shown(pager.settledPage)
      host.sync()
    }
  }
  // On the television too, while one is connected.
  val castRow = snapshot.keyOrNull(ui.current)
  LaunchedEffect(castRow, cast.isConnected) {
    if (!cast.isConnected || castRow == null) return@LaunchedEffect
    session.need(listOf(castRow))
    val photo = withTimeoutOrNull(DETAILS_MS) { snapshotFlow { session.details[castRow] }.first { it != null } } ?: return@LaunchedEffect
    if (casting.show(photo) == CastShown.DeviceOnly) ui.interacted = System.nanoTime()
  }
  LaunchedEffect(ui.current, snapshot) {
    val around = (ui.current - 1..ui.current + 2).filter { it in 0 until snapshot.size }.map(snapshot::key)
    session.need(around)
  }

  // The screen stays on while it plays (`wakelock_plus` in Flutter, for as long as the page is open).
  val view = LocalView.current
  DisposableEffect(view) {
    view.keepScreenOn = true
    onDispose { view.keepScreenOn = false }
  }
  LaunchedEffect(Unit) { onCovers(true) }
  DisposableEffect(Unit) { onDispose { onCovers(false) } }
  SystemBars(ui.controls)

  // With TalkBack the controls stay; otherwise they go after the time the user gives to read.
  val explored = remember(context) { context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true }
  LaunchedEffect(explored) { if (explored) ui.controls = true }
  val a11y = androidx.compose.ui.platform.LocalAccessibilityManager.current
  LaunchedEffect(ui.controls, ui.paused, ui.interacted, settingsOpen) {
    if (!ui.controls || ui.paused || explored || settingsOpen) return@LaunchedEffect
    delay(a11y?.calculateRecommendedTimeoutMillis(CONTROLS_MS, containsIcons = true, containsControls = true) ?: CONTROLS_MS)
    ui.controls = false
  }

  fun toggle() {
    if (clock.paused) clock.resume() else clock.pause()
    host.sync()
    ui.interacted = System.nanoTime()
  }

  fun leave() = stage.showEnded(visit)

  OnBack(BackLayer.Viewer) { leave() }

  Box(
    modifier.fillMaxSize().background(Color.Black).testTag("slideshow").semantics {
      testTagsAsResourceId = true
      customActions = listOf(
        CustomAccessibilityAction(strings.get(if (ui.paused) S.play else S.pause)) { toggle(); true },
        CustomAccessibilityAction(strings.get(S.next)) {
          clock.goToNext()
          host.sync()
          true
        },
        CustomAccessibilityAction(strings.get(S.exit_slideshow)) { leave(); true },
      )
    },
  ) {
    HorizontalPager(
      pager,
      Modifier.fillMaxSize().testTag("slideshow-pages"),
      beyondViewportPageCount = 1,
      key = { session.snapshot?.takeIf { s -> it < s.size }?.let { s -> "${s.keyHigh(it)}:${s.keyLow(it)}" } ?: "$it" },
    ) { index ->
      val list = session.snapshot ?: return@HorizontalPager
      if (index >= list.size) return@HorizontalPager
      val row = list.key(index)
      Slide(stage, session, ui, settings.look, row, list.colors.getOrNull(index) ?: 0, index == ui.current, list.flagsAt(index) and TileFlags.VIDEO != 0 && settings.playVideos) {
        ui.controls = !ui.controls
        ui.interacted = System.nanoTime()
      }
    }
    // The slide that was, fading over the one that is.
    ui.leaving?.let { (bitmap, zoom) ->
      Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = ui.fade.value }.testTag("slideshow-leaving")) {
        drawSlide(bitmap, settings.look, zoom, null)
      }
    }
    Controls(ui, cast.isConnected, rtl, onBack = ::leave, onToggle = ::toggle, onSettings = {
      if (!clock.paused) {
        clock.pause()
        host.sync()
      }
      settingsOpen = true
    })
  }
  if (settingsOpen) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    Sheet(tr(S.slideshow), { settingsOpen = false }, Modifier.testTag("slideshow-settings"), sheet) {
      SlideshowOptions(settings, { edit -> stage.changeSettings { it.copy(slideshow = edit(it.slideshow)) } }, isTitled = false)
    }
  }
}

/** One photo or video of the slideshow: its picture as the look wants it, slowly zooming while it is the current one. */
@Composable
private fun Slide(
  stage: ViewerStage,
  session: ViewerSession,
  ui: ShowState,
  look: SlideshowLook,
  row: RowKey,
  color: Int,
  isCurrent: Boolean,
  playsVideo: Boolean,
  onTap: () -> Unit,
) {
  val policy = LocalMotionPolicy.current
  val photo = session.details[row]
  var picture by remember(row) { mutableStateOf<Bitmap?>(null) }
  var soft by remember(row) { mutableStateOf<Bitmap?>(null) }
  LaunchedEffect(photo?.ref, photo?.contentVersion) {
    if (photo == null || !mayShow(photo.visibility, de.opennoodle.gallery.core.api.ViewerOrigin.Other)) return@LaunchedEffect
    try {
      // The thumbnail first, then the preview the size of the screen.
      if (picture == null) picture = stage.pictures.load(photo, ImagePurpose.Cell, CELL_SIDE).bitmap.also { ui.drawn[row] = it }
      if (look == SlideshowLook.Blurred) picture?.let { small -> soft = softOf(small) }
      val small = picture
      picture = stage.pictures.load(photo, ImagePurpose.Preview, stage.screenSide()).bitmap.also { ui.drawn[row] = it }
      if (small !== picture) ui.release(small)
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
    }
  }
  DisposableEffect(row) {
    onDispose {
      ui.drawn.remove(row)
      soft?.recycle()
      ui.release(picture)
    }
  }
  val locale = LocalStrings.current.locale.locale
  val date = remember(photo, locale) { photo?.let { dayAndTime(it, locale) }.orEmpty() }
  BoxWithConstraints(
    Modifier.fillMaxSize().testTag(if (isCurrent) "slide-current" else "slide")
      .semantics {
        contentDescription = date
        onClick { onTap(); true }
      }
      .pointerInput(onTap) { detectTapGestures { onTap() } },
  ) {
    // A zoomed slide stays within its page, so that its neighbour does not show it at the edge.
    Canvas(Modifier.fillMaxSize().clipToBounds()) {
      val zoom = if (isCurrent) slideZoom(ui.progress, ui.zoomOut, policy.reduced) else slideZoom(0f, !ui.zoomOut, policy.reduced)
      val shown = picture
      if (shown == null || shown.isRecycled) drawRect(Color(color or 0xFF000000.toInt()).copy(alpha = .35f)) else drawSlide(shown, look, zoom, soft)
    }
    if (isCurrent && playsVideo && photo != null && photo.isVideo()) {
      SlideVideo(stage, ui, photo, look, IntSize(constraints.maxWidth, constraints.maxHeight))
    }
  }
}

/** A video of the slideshow plays once, to its end, with the slideshow (`_SlideshowVideo`: no loop). */
@Composable
private fun SlideVideo(stage: ViewerStage, ui: ShowState, photo: AssetDetails, look: SlideshowLook, size: IntSize) {
  val clip = remember(photo.ref) { stage.clips.open(photo, false) } ?: return
  var frame by remember(clip) { mutableStateOf(false) }
  val view = remember(clip) { mutableStateOf<TextureView?>(null) }
  DisposableEffect(clip) {
    ui.clip = clip
    ui.clipRow = photo.ref.row
    ui.clipEnded = false
    onDispose {
      if (ui.clip === clip) {
        ui.clip = null
        ui.clipRow = null
      }
      clip.release()
    }
  }
  LaunchedEffect(clip, view.value) {
    val into = view.value ?: return@LaunchedEffect
    clip.loop(false)
    clip.start(into, object : Clip.Listener {
      override fun onFrame() {
        frame = true
      }

      override fun onEnd() {
        ui.clipEnded = true
        ui.onVideoEnd()
      }

      override fun onFailed() = Unit

      override fun onInterrupted() {
        ui.onVideoInterrupted()
      }
    })
    clip.play(!ui.paused)
  }
  val w = photo.width ?: size.width
  val h = photo.height ?: size.height
  val k = if (look == SlideshowLook.Cover) max(size.width / w.toFloat(), size.height / h.toFloat()) else min(size.width / w.toFloat(), size.height / h.toFloat())
  val vw = (w * k).roundToInt()
  val vh = (h * k).roundToInt()
  Box(Modifier.fillMaxSize(), Alignment.Center) {
    AndroidView(
      { TextureView(it).also { made -> view.value = made } },
      Modifier.graphicsLayer { alpha = if (frame) 1f else 0f }.testTag("slideshow-clip")
        .then(Modifier.layoutSize(vw, vh)),
    )
  }
}

private fun Modifier.layoutSize(width: Int, height: Int) = this.then(
  Modifier.layout { measurable, _ ->
    val placeable = measurable.measure(androidx.compose.ui.unit.Constraints.fixed(width.coerceAtLeast(1), height.coerceAtLeast(1)))
    layout(placeable.width, placeable.height) { placeable.place(IntOffset.Zero) }
  },
)

/** Back, the slideshow's name, play or pause and its settings; under them how much of the slide's time has passed. */
@Composable
private fun Controls(ui: ShowState, casting: Boolean, rtl: Boolean, onBack: () -> Unit, onToggle: () -> Unit, onSettings: () -> Unit) {
  val policy = LocalMotionPolicy.current
  AnimatedVisibility(ui.controls, enter = fadeIn(policy.fade()), exit = fadeOut(policy.fade())) {
    Column(Modifier.fillMaxWidth().background(OnPhoto.scrim).testTag("slideshow-controls")) {
      Row(
        Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(8.dp).fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        RoundButton(de.opennoodle.gallery.ui.design.components.Icons.Back, tr(S.exit_slideshow), "slideshow-back", tint = OnPhoto.content, onClick = onBack)
        Text(
          tr(S.slideshow), Modifier.weight(1f).padding(start = 6.dp).semantics { heading() }, color = OnPhoto.content, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
          maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (casting) RoundButton(ViewerIcons.CastConnected, tr(S.cast), "slideshow-casting", Modifier.on(true), tint = OnPhoto.content) { }
        RoundButton(if (ui.paused) ViewerIcons.Play else ViewerIcons.Pause, tr(if (ui.paused) S.play else S.pause), "slideshow-play", tint = OnPhoto.content, onClick = onToggle)
        RoundButton(de.opennoodle.gallery.ui.design.components.Icons.Settings, tr(S.slideshow_settings), "slideshow-settings-button", tint = OnPhoto.content, onClick = onSettings)
      }
      // The bar fills the way the words read.
      Canvas(
        Modifier.fillMaxWidth().height(4.dp).testTag("slideshow-progress")
          .semantics { progressBarRangeInfo = ProgressBarRangeInfo(ui.progress, 0f..1f) },
      ) {
        val filled = size.width * ui.progress.coerceIn(0f, 1f)
        drawRect(Color.White.copy(.25f))
        drawRect(Color.White, topLeft = androidx.compose.ui.geometry.Offset(if (rtl) size.width - filled else 0f, 0f), size = androidx.compose.ui.geometry.Size(filled, size.height))
      }
    }
  }
}

/** [bitmap] as [look] wants it, zoomed by [zoom] around the middle; [soft] is the blurred copy behind a whole photo. */
private fun DrawScope.drawSlide(bitmap: Bitmap, look: SlideshowLook, zoom: Float, soft: Bitmap?) {
  if (bitmap.isRecycled) return
  val image = bitmap.asImageBitmap()
  val w = bitmap.width.toFloat()
  val h = bitmap.height.toFloat()
  if (look == SlideshowLook.Blurred) {
    val back = soft?.takeIf { !it.isRecycled }
    if (back != null) {
      val k = max(size.width / back.width, size.height / back.height)
      val bw = back.width * k
      val bh = back.height * k
      drawImage(
        back.asImageBitmap(), dstOffset = IntOffset(((size.width - bw) / 2).roundToInt(), ((size.height - bh) / 2).roundToInt()),
        dstSize = IntSize(bw.roundToInt(), bh.roundToInt()), filterQuality = FilterQuality.Low,
      )
      drawRect(Color.Black.copy(alpha = .2f))
    }
  }
  val fit = if (look == SlideshowLook.Cover) max(size.width / w, size.height / h) else min(size.width / w, size.height / h)
  val k = fit * zoom
  val dw = w * k
  val dh = h * k
  drawImage(
    image, dstOffset = IntOffset(((size.width - dw) / 2).roundToInt(), ((size.height - dh) / 2).roundToInt()),
    dstSize = IntSize(dw.roundToInt(), dh.roundToInt()), filterQuality = FilterQuality.High,
  )
}

/** A copy of [small] so small that drawn large it is a blur: no blur effect, which needs Android 12 and a buffer). */
private fun softOf(small: Bitmap): Bitmap? = if (small.isRecycled || small.width == 0 || small.height == 0) null else {
  val side = SOFT_SIDE.toFloat() / max(small.width, small.height)
  small.scale(max(1, (small.width * side).roundToInt()), max(1, (small.height * side).roundToInt()))
}

@Composable
private fun Black(modifier: Modifier) = Box(modifier.fillMaxSize().background(Color.Black).testTag("slideshow"))

internal fun IndexSnapshot.keyOrNull(position: Int): RowKey? = if (position in 0 until size) key(position) else null

private const val OVER_VIEWER = 1_000
private const val CONTROLS_MS = 3_000L
private const val SOFT_SIDE = 24
private const val DETAILS_MS = 5_000L
