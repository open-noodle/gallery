package de.opennoodle.gallery.feature.viewer

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.viewer.DetailsPage
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.shell.OnBackGesture
import de.opennoodle.gallery.ui.design.shell.LightBarIcons
import de.opennoodle.gallery.ui.motion.BackCurve
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * The open photo of [stage], over everything, or nothing. [onCovers]: the viewer hides the whole screen and nothing beneath needs
 * drawing. [details] is what dragging up shows.
 */
@Composable
fun ViewerOverlay(
  stage: ViewerStage,
  onCovers: (Boolean) -> Unit,
  modifier: Modifier = Modifier,
  /** The system's bars go with the viewer's own; a benchmark keeps them, as Android asks once whether that was meant. */
  immersive: Boolean = true,
  details: @Composable (AssetDetails) -> Unit = { BasicDetails(it) },
) {
  // A video this window did not take yet does not play on unseen once the app is left.
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  DisposableEffect(stage, lifecycle) {
    val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP && !stage.isMadeAgain()) stage.kept?.release() }
    lifecycle.addObserver(observer)
    onDispose { lifecycle.removeObserver(observer) }
  }
  val opened = stage.opened
  if (opened == null) {
    LaunchedEffect(Unit) { onCovers(false) }
    if (!stage.isWarm) Warm(stage)
    return
  }
  WindowLightOverATurn()
  // Each window counts its openings anew, and what is saved of one is found by its number: it keeps the one it had in the first window.
  val ahead = rememberSaveable(stage, saver = Saver<Int, Int>(save = { stage.visit + it }, restore = { it - stage.visit })) { 0 }
  key(stage.visit + ahead) { Viewer(stage, opened, onCovers, modifier, immersive, details) }
}

/**
 * The viewer's parts, composed, measured and drawn once unseen a while after the screen came up: the first opening found its
 * code cold and took 75 ms on the A52, then 15 (the viewer's bench).
 */
@Composable
private fun Warm(stage: ViewerStage) {
  var now by remember { mutableStateOf(false) }
  LaunchedEffect(Unit) {
    delay(WARM_AFTER_MS)
    now = true
    repeat(WARM_FRAMES) { withFrameNanos { } }
    stage.isWarm = true
  }
  if (!now) return
  val photo = remember {
    AssetDetails(
      de.opennoodle.gallery.core.model.AssetRef(RowKey(0, 0), de.opennoodle.gallery.core.model.RemoteId(0, 0), null), null, de.opennoodle.gallery.core.api.AssetKind.Image, "", 0, null, null, null, null,
      false, false, null, false, false, null, null, null, null, null, null, null, 0,
    )
  }
  Box(Modifier.fillMaxSize().graphicsLayer { alpha = 0f }.clearAndSetSemantics { }) {
    val pager = rememberPagerState { 2 }
    HorizontalPager(pager, Modifier.fillMaxSize()) { Canvas(Modifier.fillMaxSize()) { drawRect(Color.Black) } }
    ViewerChrome(
      stage, de.opennoodle.gallery.core.api.ViewerOrigin.Main, photo, emptyList(), true, true, false, remember { Player() }, remember { PictureNote() },
      onStack = {}, stackShown = null, onBack = {}, onDetails = {}, onMotion = {},
    )
    VideoControls(remember { Player() })
  }
}

/** What moves while the viewer is open. */
@Stable
internal class ViewerMotion(
  reduced: Boolean,
  /** What the window before left of the photo (a turn): it is there at once, without a flight. */
  given: KeptPicture.Kept? = null,
  val details: ViewerDetails = ViewerDetails(),
) {
  /** 0 in its cell, 1 on the screen. Below 0 and above 1 while a spring overshoots. */
  val open = Animatable(if (given != null) 1f else 0f)

  /** Reduced motion has a fade instead of the flight. */
  val fade = Animatable(if (reduced && given == null) 0f else 1f)
  val drag = Animatable(Offset.Zero, Offset.VectorConverter)

  /** The page in front. */
  var page by mutableStateOf<PageDetails?>(null)

  /** 0 the photo alone, 1 its details are open. */
  val info get() = page?.openness ?: 0f

  /** Its cell, in the viewer's own pixels; null when there is none to fly to. */
  var cell by mutableStateOf<RectF?>(null)
  var corner by mutableFloatStateOf(0f)
  var isClosing by mutableStateOf(false)

  /** It has arrived once: from now on pictures may be decoded and swapped. */
  var landed by mutableStateOf(given != null)

  /** Something beneath must show: a drag or a back gesture has begun. */
  var peeking by mutableStateOf(false)

  /** The picture the flight starts with. */
  var first by mutableStateOf(given?.bitmap)

  /** The flight has begun: until then nothing of the viewer is drawn and its tile stays, so no grey stand-in shows while the picture is read. */
  var started by mutableStateOf(given != null)

  /** [first] was given: the page lets go of it, once it has a sharper one or goes. */
  val isGiven = given != null

  /** What the given one is. */
  val made = given?.made

  /** [first] is a page's now, which hands it on or lets go of it. Until then the viewer does. */
  var hasPage = false

  /** Where the viewer is in the window. */
  var origin = Offset.Zero

  /** Pixels per dp. */
  var dp = 1f

  var closing: Job? = null
}

@Composable
private fun Viewer(stage: ViewerStage, opened: OpenPhoto, onCovers: (Boolean) -> Unit, modifier: Modifier, immersive: Boolean, details: @Composable (AssetDetails) -> Unit) {
  val scope = rememberCoroutineScope()
  val visit = stage.visit
  val session = remember { stage.openSource(opened.scope)?.let { ViewerSession(it, scope) } }
  if (session == null) {
    LaunchedEffect(Unit) { stage.closed(visit) }
    return
  }
  DisposableEffect(session) { onDispose { session.source.close() } }
  LaunchedEffect(session) { session.follow() }
  val policy = LocalMotionPolicy.current
  val given = remember { stage.keptPicture?.take(opened.row) }
  // Open details come back after the process was ended or the window was made again, as does what is typed into them.
  val opens = rememberSaveable(saver = ViewerDetails.Saver) { ViewerDetails() }
  val m = remember { ViewerMotion(policy.reduced, given, opens) }
  val snapshot = session.snapshot
  LaunchedEffect(Unit) { if (!m.isGiven) m.first = stage.prepared(opened.row) }
  // The flight's picture goes with the viewer; the stage let go of what it had prepared when it closed.
  DisposableEffect(Unit) {
    onDispose {
      // Made again before its list was read, no page had what the window before left: it goes on to the next one.
      if (given != null && !m.hasPage && stage.isMadeAgain() && stage.opened?.row == given.row) {
        stage.keptPicture?.put(given)
      } else {
        m.first?.takeIf { stage.opened == null }?.recycle()
      }
    }
  }
  // A list that is still being read after a start may be empty at first: it is waited for, not taken for one that emptied.
  val seen = remember { BooleanArray(1) }
  if (snapshot == null || snapshot.size == 0) {
    given?.let { StandIn(it, opens, modifier) }
    // One that had photos and has none now closes at once (`asset_viewer.page.dart`).
    LaunchedEffect(session.failed, seen[0]) {
      if (!session.failed && !seen[0]) delay(FIRST_LIST_MS)
      stage.closed(visit)
    }
    return
  }
  seen[0] = true
  val start = remember { follow(snapshot, opened.row, 0) }
  // A restored opening whose photo is not in its list closes rather than show another (#1474).
  if (start !is Follow.At || stage.isRestored && !start.isSame) {
    LaunchedEffect(Unit) { stage.closed(visit) }
    return
  }
  // Not saved with the window: the stage keeps which photo is open, and where it is now is found from that (#1474).
  val pager = remember { PagerState(start.position) { session.snapshot?.size ?: 0 } }
  // The pager finds the open photo in another list by itself, but only once it is laid out. Until then its page would not be the one in front,
  // and a video in it would start anew.
  DisposableEffect(session, pager) {
    session.onList = { next ->
      val page = pager.currentPage
      val open = session.snapshot?.takeIf { page < it.size }?.key(page)
      val to = if (open == null || pager.isScrollInProgress) null else follow(next, open, page) as? Follow.At
      if (to != null && to.position != page) pager.requestScrollToPage(to.position)
    }
    onDispose { session.onList = {} }
  }
  ViewerContent(stage, opened, session, m, pager, start.row, onCovers, modifier, immersive, details)
}

/** Where the photo of the window before lies in this one, while its list is still being read: the page draws it in the same place. */
@Composable
private fun StandIn(kept: KeptPicture.Kept, details: ViewerDetails, modifier: Modifier) {
  Canvas(modifier.fillMaxSize().testTag("viewer-turned")) {
    drawRect(backdrop(kept.color.takeIf { it != 0 } ?: 0xFF000000.toInt()))
    val fit = RectF().also { fitRect(kept.bitmap.width, kept.bitmap.height, size.width, size.height, it) }
    fit.offset(0f, -details.at(kept.row, DetailsPage(size.height, fit.height(), density)).toFloat())
    drawIntoCanvas { if (!kept.bitmap.isRecycled) it.nativeCanvas.drawBitmap(kept.bitmap, null, fit, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)) }
  }
}

/** Black, a little of the photo's own color in it. */
private fun backdrop(color: Int) = androidx.compose.ui.graphics.lerp(Color.Black, Color(color), BACKDROP_TINT)

@Composable
private fun ViewerContent(
  stage: ViewerStage,
  opened: OpenPhoto,
  session: ViewerSession,
  m: ViewerMotion,
  pager: PagerState,
  firstRow: RowKey,
  onCovers: (Boolean) -> Unit,
  modifier: Modifier,
  immersive: Boolean,
  detailsSlot: @Composable (AssetDetails) -> Unit,
) {
  val scope = rememberCoroutineScope()
  val policy = LocalMotionPolicy.current
  val haptics = LocalHaptics.current
  val density = LocalDensity.current
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val settings by stage.settings.collectAsStateWithLifecycle()
  val online by stage.isOnline.collectAsStateWithLifecycle()
  val visit = stage.visit
  val snapshot = session.snapshot ?: return

  // The photo the viewer is at: it changes when a swipe ends, so that a video plays on while it is dragged.
  var row by remember { mutableStateOf(firstRow) }
  val settled = pager.settledPage.coerceIn(0, (snapshot.size - 1).coerceAtLeast(0))
  LaunchedEffect(pager.settledPage) {
    val list = session.snapshot ?: return@LaunchedEffect
    if (list.size == 0 || pager.settledPage !in 0 until list.size) return@LaunchedEffect
    val now = list.key(pager.settledPage)
    if (now != row) {
      row = now
      stage.moved(now)
    }
  }
  // It started on another photo than it was asked (a neighbour, or the same photo's server row): that is the one saved.
  LaunchedEffect(Unit) { if (firstRow != opened.row) stage.moved(firstRow) }
  // The list changed under it: it follows its photo, and closes when nothing is left.
  LaunchedEffect(snapshot) {
    when (val next = follow(snapshot, row, pager.currentPage)) {
      Follow.Close -> close(stage, m, scope, policy, visit, row, Offset.Zero)
      is Follow.At -> {
        if (next.position != pager.currentPage) pager.scrollToPage(next.position)
        if (next.row != row) {
          row = next.row
          stage.moved(next.row)
        }
      }
    }
  }
  val current = session.details[row]
  // The window before left the video of another photo: it is not shown any more.
  LaunchedEffect(current?.ref) { current?.let { stage.kept?.only(it.ref) } }
  LaunchedEffect(settled, snapshot) {
    val around = (settled - 2..settled + 2).filter { it in 0 until snapshot.size }.map(snapshot::key)
    session.need(around)
  }
  // A locked photo is not shown outside the locked folder, whatever list it came in.
  if (current != null && !mayShow(current.visibility, opened.origin)) {
    LaunchedEffect(current) { stage.closed(visit) }
    return
  }

  val chrome = remember { Chrome(isVideo = snapshot.flags.getOrNull(pager.currentPage)?.let { it and de.opennoodle.gallery.core.api.TileFlags.VIDEO != 0 } ?: false) }
  var chromeShown by remember { mutableStateOf(chrome.shown) }
  // A video opens without them, also where the list did not say it is one.
  LaunchedEffect(Unit) {
    val first = snapshotFlow { session.details[firstRow] }.first { it != null }!!
    if (first.isVideo() && row == firstRow) {
      chrome.show(false)
      chromeShown = false
    }
  }
  var zoomed by remember { mutableStateOf(false) }
  LaunchedEffect(zoomed) {
    chrome.zoomed(zoomed)
    chromeShown = chrome.shown
  }
  var motionPlaying by remember { mutableStateOf(false) }
  LaunchedEffect(row) { motionPlaying = false }
  // The window before left the video that plays here (#1480): it is taken up where it is, without an opening of its own.
  val handed = remember { stage.kept?.of(firstRow) }
  val player = remember { Player() }
  // The motion of a motion photo plays once, and then it is the photo again.
  LaunchedEffect(player) { snapshotFlow { player.ended }.collect { if (it) motionPlaying = false } }
  val note = remember { PictureNote() }
  // The picture of a stack that is shown instead of its cover.
  val stackShown = remember { mutableStateMapOf<RowKey, AssetDetails>() }

  // ---- Spatial Scene and people's moments in videos
  val spatial = remember { SpatialState(stage.extras, scope) }
  val moments = remember {
    MomentsState(stage.extras, scope, firstRow.takeIf { opened.person != null }, opened.person, goes = handed?.hasArrived != true, boxed = handed?.face)
  }
  DisposableEffect(spatial) { onDispose { spatial.close() } }
  LaunchedEffect(row, current, online) {
    val photo = current ?: return@LaunchedEffect
    spatial.read(row, photo)
    moments.read(row, photo)
  }
  // Another photo: the scene and the moments of the last one go.
  LaunchedEffect(row) {
    if (spatial.on != null && spatial.on != row) spatial.leave()
    moments.moved(row)
  }
  // Opened from somebody's page: their moments are read as soon as it is known who is in it.
  LaunchedEffect(row, moments.people[row]) {
    val (at, person) = moments.pending ?: return@LaunchedEffect
    if (at == row) moments.peopleOf(row).firstOrNull { it.person == person }?.let { moments.load(row, it) }
  }
  LaunchedEffect(row, player) {
    snapshotFlow { listOf(player.playing, player.position, player.isStarted, player.hasClip, moments.moments.size, moments.pending) }.collect {
      moments.arrive(row, player)
      player.hasArrived = moments.hasArrived
      moments.followed(row, player)
    }
  }
  if (spatial.scene?.row == row) SceneMotion(spatial)

  // ---- the text the server read in the photo shown: off again for every other one, a picture of a stack included
  val text = remember { TextState() }
  val textOf = (stackShown[row] ?: current)?.takeIf { !it.isVideo() }?.ref?.remote
  LaunchedEffect(textOf) {
    if (textOf == null) text.read(null, emptyList()) else stage.texts.of(textOf).collect { text.read(textOf, it) }
  }

  // ---- open: from the tile, or growing from 90% where there is none
  LaunchedEffect(Unit) {
    val places = stage.places()
    if (stage.fromTile && places != null) {
      places.rectOf(firstRow)?.let { m.cell = RectF(it).apply { offset(-m.origin.x, -m.origin.y) } }
      m.corner = places.corner
    }
    if (m.first == null) {
      // A short wait for the tile's picture, so that the flight is sharp; the color flies otherwise.
      m.first = withTimeoutOrNull(FIRST_PICTURE_MS) {
        session.need(listOf(firstRow))
        val photo = snapshotFlow { session.details[firstRow] }.first { it != null }!!
        // A photo just uploaded may have no small picture on the server yet: the color flies then.
        try {
          stage.pictures.load(photo, ImagePurpose.Whole, CELL_SIDE).bitmap
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          null
        }
      }
    }
    m.started = true
    if (handed != null || m.isGiven) {
      m.open.snapTo(1f)
      m.fade.snapTo(1f)
    } else if (policy.reduced) {
      m.open.snapTo(1f)
      policy.fading { m.fade.animateTo(1f, policy.fade()) }
    } else {
      m.open.animateTo(1f, policy.movement(Spring.Landing))
    }
    m.landed = true
  }
  // The cell under it stays empty, and follows the photo through the list.
  LaunchedEffect(row) {
    val places = stage.places() ?: return@LaunchedEffect
    snapshotFlow { m.started }.first { it }
    if (!policy.reduced) places.hidden = row
    if (row != firstRow && !m.isClosing) {
      if (places.rectOf(row) == null) places.reveal(row)
      withFrameNanos { }
      m.cell = places.rectOf(row)?.let { RectF(it).apply { offset(-m.origin.x, -m.origin.y) } }
    }
  }
  DisposableEffect(Unit) { onDispose { stage.places()?.hidden = null } }

  val covers by remember { derivedStateOf { m.open.value >= 1f && m.fade.value >= 1f && !m.isClosing && !m.peeking && m.drag.value == Offset.Zero } }
  LaunchedEffect(covers) { onCovers(covers) }
  DisposableEffect(Unit) { onDispose { onCovers(false) } }
  SystemBars(!immersive || chromeShown && !zoomed || m.details.isOpen, isNavigationLight = !m.details.isOpen)
  val light by remember { derivedStateOf { windowLight(settings.hdr, m.landed, m.isClosing, stage.show != null, note.settled) } }
  WindowBrightness(light)

  fun showDetails(on: Boolean) {
    val page = m.page ?: return
    if (on) m.details.open() else m.details.close()
    scope.launch { page.goTo(if (on) page.stop else 0, policy.ofPage()) }
  }
  // What is written in the details of a photo is saved when it is swiped away.
  val focus = LocalFocusManager.current
  LaunchedEffect(row) { focus.clearFocus() }
  OnBack(BackLayer.Details, m.details.isOpen && !m.isClosing) { showDetails(false) }
  OnBackGesture(BackLayer.Viewer, !m.isClosing) { gesture ->
    try {
      m.peeking = true
      prepareClose(stage, m, row)
      gesture.collect { m.open.snapTo(1f - BACK_PULL * BackCurve.transform(it.progress)) }
    } catch (e: CancellationException) {
      m.peeking = false
      scope.launch { m.open.animateTo(1f, policy.movement(Spring.Landing)) }
      throw e
    }
    close(stage, m, scope, policy, visit, row, Offset.Zero)
  }

  BoxWithConstraints(
    modifier.fillMaxSize().testTag("viewer").semantics { testTagsAsResourceId = true }
      .onGloballyPositioned { m.origin = it.positionInWindow() }
      .graphicsLayer { alpha = m.fade.value },
  ) {
    val w = constraints.maxWidth.toFloat()
    val h = constraints.maxHeight.toFloat()
    val dp = density.density
    m.dp = dp
    fun pull() = (max(0f, m.drag.value.y) / (h * .5f)).coerceIn(0f, 1f)
    val color = snapshot.colors.getOrNull(settled)?.takeIf { it != 0 } ?: 0xFF000000.toInt()
    // Black, a little of the photo's own color in it, giving way as it is dragged.
    Canvas(Modifier.fillMaxSize()) {
      drawRect(backdrop(color), alpha = (m.open.value * (1 - pull() * .85f)).coerceIn(0f, 1f))
    }
    val actions = remember(stage, scope) { PageActions() }
    actions.onTap = { x ->
      when (tapIs(x, w, settings.tapToNavigate, rtl)) {
        TapIs.Toggle -> {
          chrome.toggle()
          chromeShown = chrome.shown
        }
        TapIs.Previous -> scope.launch { if (pager.currentPage > 0) pager.scrollToPage(pager.currentPage - 1) }
        TapIs.Next -> scope.launch { if (pager.currentPage < snapshot.size - 1) pager.scrollToPage(pager.currentPage + 1) }
      }
    }
    actions.onCatch = { catchClose(m, scope) }
    actions.onDrag = { delta ->
      scope.launch {
        if (!m.peeking) {
          m.peeking = true
          prepareClose(stage, m, row)
        }
        m.drag.snapTo(m.drag.value + delta / m.open.value.coerceIn(.3f, 1f))
      }
    }
    actions.onDragEnd = { speed ->
      scope.launch {
        when {
          dismisses(m.drag.value.y, speed.y, dp) || m.open.value < .4f -> {
            haptics.play(Haptic.End)
            close(stage, m, scope, policy, visit, row, speed)
          }
          else -> {
            launch { m.open.animateTo(1f, policy.movement(Spring.Landing)) }
            m.drag.animateTo(Offset.Zero, policy.movement(Spring.Recoil), speed)
            m.peeking = false
          }
        }
      }
    }
    actions.onZoomed = { zoomed = it }
    actions.onMotion = { motionPlaying = it }

    // Not only [PagerState.isScrollInProgress]: the end of a fling in the details reaches the pager, which moves for a moment and goes nowhere.
    val isPagerStill by remember { derivedStateOf { !pager.isScrollInProgress || pager.currentPageOffsetFraction == 0f } }
    val isStill by remember { derivedStateOf { isPagerStill && m.page?.scroll?.isScrollInProgress != true } }
    HorizontalPager(
      pager,
      Modifier.fillMaxSize().testTag("viewer-pages"),
      pageSpacing = PAGE_GAP,
      beyondViewportPageCount = 1,
      userScrollEnabled = !zoomed && !m.isClosing && m.landed,
      // Kept in a bundle: a key the system can store.
      key = { session.snapshot?.takeIf { s -> it < s.size }?.let { s -> "${s.keyHigh(it)}:${s.keyLow(it)}" } ?: "$it" },
    ) { index ->
      val list = session.snapshot ?: return@HorizontalPager
      if (index >= list.size) return@HorizontalPager
      val pageRow = list.key(index)
      val isCurrent = index == pager.currentPage
      Box(Modifier.fillMaxSize()) {
        PhotoPage(
          stage, session, m, actions, pageRow, firstRow, stackShown[pageRow], list.colors.getOrNull(index) ?: 0, isCurrent,
          isCurrent && index == pager.settledPage && isPagerStill, settings, online, motionPlaying && pageRow == row, player, note, w, h, ::pull,
          spatial, moments.box?.takeIf { it.row == pageRow }, text,
          isVisible = { abs(pager.currentPage + pager.currentPageOffsetFraction - index) < 1f }, isStill = { isStill },
          onCloseDetails = { showDetails(false) }, details = detailsSlot,
        )
      }
    }

    // While a television shows photos, it shows the one open here (`asset_viewer.page.dart`, `_handleCasting`).
    val cast by stage.casting.state.collectAsStateWithLifecycle()
    var castOpen by remember { mutableStateOf(false) }
    var told by remember { mutableStateOf<String?>(null) }
    val strings = de.opennoodle.gallery.ui.design.strings.LocalStrings.current
    val castPhoto = stackShown[row] ?: current
    LaunchedEffect(castPhoto?.ref, cast.isConnected) {
      if (!cast.isConnected || castPhoto == null) return@LaunchedEffect
      when (val shown = stage.casting.show(castPhoto)) {
        de.opennoodle.gallery.core.api.CastShown.DeviceOnly -> told = strings.get(de.opennoodle.gallery.ui.design.strings.S.local_asset_cast_failed)
        is de.opennoodle.gallery.core.api.CastShown.Failed -> told = strings.get(errorText(shown.error))
        else -> Unit
      }
    }
    if (castOpen) CastDialog(stage.casting, online) { castOpen = false }

    val photo = stackShown[row] ?: current
    if (photo != null && current != null) {
      val visible by remember { derivedStateOf { !m.isClosing && m.drag.value == Offset.Zero && m.info < .4f && m.open.value > .72f } }
      ViewerChrome(
        stage, opened.origin, photo, session.stacks[row].orEmpty(), chromeShown && !zoomed && visible, online, motionPlaying, player, note,
        onStack = { stackShown[row] = it }, stackShown = stackShown[row],
        onBack = { close(stage, m, scope, policy, visit, row, Offset.Zero) },
        onDetails = { showDetails(true) },
        onMotion = { motionPlaying = !motionPlaying },
        extras = ChromeExtras(row, spatial, moments, text),
        modifier = Modifier.graphicsLayer {
          alpha = ((m.open.value - .72f) / .28f).coerceIn(0f, 1f) * (1 - m.info * 2).coerceIn(0f, 1f)
        },
        onSlideshow = { stage.play(opened.scope, row) },
        onCast = { castOpen = true },
        told = told,
        onTold = { told = null },
      )
      LaunchedEffect(row, current.stack) { session.needStack(row, current) }
      DetailsBars(m) { showDetails(false) }
    }
  }
}

/** What a page tells the viewer; set anew with each composition, read when it happens. */
internal class PageActions {
  var onTap: (Float) -> Unit = {}
  var onCatch: () -> Unit = {}
  var onDrag: (Offset) -> Unit = {}
  var onDragEnd: (Offset) -> Unit = {}
  var onZoomed: (Boolean) -> Unit = {}
  var onMotion: (Boolean) -> Unit = {}
}

/** Where the photo goes back to: its cell now, scrolled into view if it has gone, empty while the photo is away. */
private suspend fun prepareClose(stage: ViewerStage, m: ViewerMotion, row: RowKey) {
  val places = stage.places() ?: run {
    m.cell = null
    return
  }
  if (places.rectOf(row) == null && places.reveal(row)) withFrameNanos { }
  m.cell = places.rectOf(row)?.let { RectF(it).apply { offset(-m.origin.x, -m.origin.y) } }
  m.corner = places.corner
  places.hidden = row
}

/** Flies home with the speed it was let go with; a finger on it catches it on the way ([catchClose]). */
private fun close(stage: ViewerStage, m: ViewerMotion, scope: CoroutineScope, policy: MotionPolicy, visit: Int, row: RowKey, speed: Offset) {
  if (m.isClosing) return
  m.isClosing = true
  m.closing = scope.launch {
    try {
      prepareClose(stage, m, row)
      m.details.close()
      launch { m.page?.goTo(0, policy.ofPage(Spring.ChromeOut)) }
      if (policy.reduced) {
        withFrameNanos { }
        policy.fading { m.fade.animateTo(0f, policy.fade()) }
      } else {
        // The throw carries on while the cell pulls the photo home.
        if (speed != Offset.Zero) launch { m.drag.animateDecay(speed, exponentialDecay(THROW_FRICTION)) }
        val toward = -(hypot(speed.x, speed.y) / SPEED_TO_PROGRESS / m.dp).coerceAtMost(MAX_CLOSE_SPEED)
        m.open.animateTo(0f, policy.movement(Spring.Flight), toward)
      }
      stage.places()?.hidden = null
      stage.closed(visit)
    } finally {
      m.closing = null
    }
  }
}

private fun catchClose(m: ViewerMotion, scope: CoroutineScope) {
  if (!m.isClosing) return
  m.closing?.cancel()
  m.isClosing = false
  scope.launch { m.drag.stop() }
  scope.launch { m.open.stop() }
}

/** The system's bars: light while the viewer is open, away while its own are. */
@Composable
internal fun SystemBars(
  shown: Boolean,
  /** What lies behind the navigation bar is dark too, and not details in the colors of the theme. */
  isNavigationLight: Boolean = true,
) {
  val view = LocalView.current
  val window = LocalContext.current.findActivity()?.window ?: return
  val controller = remember(window) { WindowCompat.getInsetsController(window, view) }
  // Over everything: what lies behind the bars is the viewer's dark ground, whatever page is beneath.
  LightBarIcons(navigation = isNavigationLight)
  DisposableEffect(controller) {
    onDispose { controller.show(WindowInsetsCompat.Type.systemBars()) }
  }
  LaunchedEffect(shown) {
    controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    if (shown) controller.show(WindowInsetsCompat.Type.systemBars()) else controller.hide(WindowInsetsCompat.Type.systemBars())
  }
}

/** HDR photos are brighter than the rest of the screen only in a window that says so, and it says so only while one is open. */
@Composable
internal fun WindowBrightness(light: WindowLight) {
  val window = LocalContext.current.findActivity()?.window ?: return
  LaunchedEffect(window, light) {
    when (light) {
      WindowLight.Full -> window.colorMode = ActivityInfo.COLOR_MODE_HDR
      WindowLight.Standard -> window.colorMode = ActivityInfo.COLOR_MODE_DEFAULT
      WindowLight.AsItIs -> Unit
    }
  }
}

/**
 * The window is given back as it was when the viewer goes. Made again (the phone turned), it hands its HDR to the next window, which has it
 * from the start, not only once the photo's preview is there: the screen would go dark and bright again.
 */
@Composable
private fun WindowLightOverATurn() {
  val activity = LocalContext.current.findActivity() ?: return
  val window = activity.window
  rememberSaveable(
    saver = Saver<Unit, Boolean>(
      save = { window.colorMode == ActivityInfo.COLOR_MODE_HDR },
      restore = { wasHdr -> if (wasHdr) window.colorMode = ActivityInfo.COLOR_MODE_HDR },
    ),
  ) { }
  DisposableEffect(window) { onDispose { if (!activity.isChangingConfigurations) window.colorMode = ActivityInfo.COLOR_MODE_DEFAULT } }
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
  is Activity -> this
  is ContextWrapper -> baseContext.findActivity()
  else -> null
}

internal fun AssetDetails.isVideo() = kind == AssetKind.Video

internal fun IndexSnapshot.flagsAt(position: Int) = flags.getOrNull(position) ?: 0

private val PAGE_GAP = 16.dp
private const val FIRST_PICTURE_MS = 80L
private const val FIRST_LIST_MS = 10_000L
private const val WARM_AFTER_MS = 1_500L
private const val WARM_FRAMES = 3
internal const val CELL_SIDE = 360
private const val BACK_PULL = .38f
private const val BACKDROP_TINT = .2f
private const val THROW_FRICTION = 2.2f
private const val SPEED_TO_PROGRESS = 2400f
private const val MAX_CLOSE_SPEED = 4f
