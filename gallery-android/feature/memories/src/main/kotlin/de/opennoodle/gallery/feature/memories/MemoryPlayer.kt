package de.opennoodle.gallery.feature.memories

import android.graphics.RectF
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.OnBackGesture
import de.opennoodle.gallery.ui.design.shell.LightBarIcons
import de.opennoodle.gallery.ui.design.components.ToastHost
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.BackCurve
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MEMORY_STAY_MILLIS
import de.opennoodle.gallery.ui.motion.MotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The running state of the player, read by what draws it. */
@Stable
internal class PlayerState(val play: MemoryPlay, val stage: MemoryStage, val scope: CoroutineScope, val policy: MotionPolicy) {
  // In thousandths, so that the spring's end is too small to be seen on a whole screen.
  private val flight = Animatable(0f)

  /** 0: in its card. 1: the whole screen. Past either end while it swings. */
  val open get() = flight.value / UNIT

  /** Fades alone when nothing moves. */
  val appear = Animatable(if (policy.reduced) 0f else 1f)
  val drag = Animatable(Offset.Zero, Offset.VectorConverter)

  /** Between memories. */
  val slide = Animatable(Offset.Zero, Offset.VectorConverter)
  val back = Animatable(0f)

  /** 1: held, nothing but the photo. */
  val quiet = Animatable(0f)

  /** 0: the marks and the buttons above are gone, for nothing was touched for a while. */
  val top = Animatable(1f)
  var isTopShown by mutableStateOf(true)
    private set

  /** How far down they reach. */
  var topEnd = 0f
  private var touches by mutableIntStateOf(0)

  /** The new slide over the old one. */
  val fade = Animatable(1f)
  var out by mutableStateOf<Slide?>(null)

  /** Asks which photo of a collage a button is about. */
  var picking by mutableStateOf<MemoryAction?>(null)

  /** The one that flies to its tile. */
  var flying by mutableStateOf<Shot?>(null)
    private set

  /** Which way the last change went. */
  var way = 1
    private set

  /** Where it flies to and from, in the player's own place. */
  var cell by mutableStateOf<RectF?>(null)

  /** To a tile of a grid instead of the card. */
  var tile by mutableStateOf<TimelineVisit?>(null)
  var closing by mutableStateOf(false)
  private var closeJob: Job? = null
  var touching by mutableStateOf(false)

  /** By the user. */
  var paused by mutableStateOf(false)
  var inFront by mutableStateOf(true)

  /** Something of the app's lies over it. */
  var covered by mutableStateOf(false)
  var clipBusy by mutableStateOf(false)
  var size by mutableStateOf(Size(1f, 1f))

  /** Below the photos of a collage, for the buttons and the writing: those lie on none of them. */
  var foot by mutableFloatStateOf(0f)
    private set
  var origin = Offset.Zero
  var direction = 1

  /** The closing page leaves by itself when it all starts over. */
  var restarting by mutableStateOf(false)

  /** What the server has accepted since it was opened. */
  val favorites = mutableStateMapOf<RemoteId, Boolean>()

  val now: Reel? get() = play.now
  val landed get() = open > .995f && !closing
  val isStill get() = slide.value == Offset.Zero && drag.value == Offset.Zero && back.value == 0f
  val running get() = landed && !touching && !paused && inFront && !covered && picking == null && quiet.value == 0f && isStill && now != null
  val isSolid get() = open > .999f && isStill && appear.value == 1f && !closing

  fun isFavorite(photo: AssetDetails) = photo.ref.remote?.let { favorites[it] } ?: photo.isFavorite

  /**
   * Where the page [off] places from the current one is, in spans. Of two neighbours the later one slides over the earlier, which stays
   * behind a little, whichever of them is current.
   */
  fun shift(off: Int, s: Float): Float = when {
    off == 0 -> if (s < 0f) s * .72f else s
    off > 0 -> s + 1f
    else -> (s - 1f) * .72f
  }

  private fun inside(rect: RectF?): RectF? = rect?.let { RectF(it).apply { offset(-origin.x, -origin.y) } }

  fun findCell() {
    cell = inside(play.cards?.rectOf(play.card.id))
  }

  suspend fun enter() {
    now?.slide?.shots?.forEach { it.take() }
    play.cards?.hidden = play.card.id
    scope.launch { policy.fading { appear.animateTo(1f, policy.fade()) } }
    flight.animateTo(UNIT, policy.movement(Spring.Flight))
  }

  /** It moves on: its card is the place it goes back to. */
  suspend fun followCard() {
    val cards = play.cards ?: return
    snapshotFlow { open > .99f }.first { it }
    if (closing) return
    cards.hidden = play.card.id
    cards.reveal(play.card.id)
  }

  /** The window has another shape, and other photos may share a slide. */
  fun fit(to: Size, foot: Float) {
    size = to
    this.foot = foot
    if (to.height > foot && play.fit(to.width.toDouble() / (to.height - foot))) {
      out = null
      picking = null
    }
  }

  fun show(k: Int, auto: Boolean) {
    val reel = now ?: return
    val from = reel.slide
    picking = null
    if (out == null || fade.value > .5f) out = from
    way = if (k >= reel.at) 1 else -1
    reel.at = k
    reel.shot.t = 0f
    reel.slide.shots.forEach { it.take() }
    scope.launch {
      fade.snapTo(0f)
      policy.fading { fade.animateTo(1f, policy.fade(if (auto) Duration.Slow else Duration.Base)) }
      out = null
    }
  }

  /** The page changes at once, and the rest of the way is a spring without overshoot (it would show the next page), so it can be caught anywhere. */
  fun go(to: Int, by: Offset, speed: Offset = Offset.Zero) {
    val from = now?.slide
    picking = null
    play.at = to
    out = if (policy.reduced) from else null
    scope.launch {
      if (policy.reduced) {
        slide.snapTo(Offset.Zero)
        fade.snapTo(0f)
        policy.fading { fade.animateTo(1f, policy.fade()) }
        out = null
      } else {
        slide.snapTo(slide.value + by)
        fade.snapTo(1f)
        slide.animateTo(Offset.Zero, policy.movement(Spring.ChromeOut), speed)
      }
      restarting = false
    }
  }

  fun memory(by: Int, atLast: Boolean = false) {
    val to = play.at + by
    if (to !in 0..play.memories.size) return
    play.rewind(to, atLast)
    go(to, Offset(size.width * by * direction, 0f))
  }

  fun step(by: Int, auto: Boolean = false) {
    when (val step = play.step(by)) {
      is Step.Photo -> show(step.k, auto)
      is Step.Memory -> memory(step.to - play.at, step.atLast)
      Step.Again -> now?.shot?.t = 0f
    }
  }

  fun restart() {
    play.rewind(0)
    restarting = !policy.reduced
    go(0, Offset(-size.width * direction, 0f))
  }

  /** Somebody is there. */
  fun wake() {
    touches++
  }

  /** The marks and the buttons above go once it has played for [stay] without a touch, and are back as soon as anything is touched or stands still. */
  suspend fun tidy(stay: Long) = coroutineScope {
    launch {
      snapshotFlow { running to touches }.collectLatest { (isRunning, _) ->
        isTopShown = true
        if (!isRunning) return@collectLatest
        delay(stay)
        isTopShown = false
      }
    }
    snapshotFlow { isTopShown }.collectLatest { shown ->
      policy.fading { top.animateTo(if (shown) 1f else 0f, policy.fade(if (shown) Duration.Quick else Duration.Slow)) }
    }
  }

  /** One photo after another, and it stands still whenever anything else is going on. */
  suspend fun clock() {
    while (true) {
      snapshotFlow { running }.first { it }
      var last = 0L
      while (running) {
        val t = withFrameNanos { it }
        val passed = if (last == 0L) 0f else ((t - last) / 1e6f).coerceAtMost(64f) / MEMORY_STAY_MILLIS
        last = t
        val shot = now?.shot ?: break
        out?.let { it.shot.t += passed }
        if (!shot.isFilm || shot.noClip) shot.t += passed
        if (shot.t >= 1f && !clipBusy) {
          // Never on to a photo that is not there yet, and not waiting for one that will not come.
          val next = play.following()
          if (next != null && !next.isSettled) withTimeoutOrNull(WAIT_MS) { snapshotFlow { next.isSettled }.first { it } }
          if (running) step(1, auto = true)
        }
      }
    }
  }

  fun close(speed: Offset = Offset.Zero, density: Float = 1f) {
    if (closing) return
    closing = true
    picking = null
    val cards = play.cards
    val id = play.card.id
    closeJob = scope.launch {
      if (cards != null) {
        cards.reveal(id)
        // A list that had to scroll needs a frame to place its card.
        if (cards.rectOf(id) == null) repeat(2) { withFrameNanos { } }
      }
      cell = inside(cards?.rectOf(id))
      cards?.hidden = id.takeIf { cell != null }
      launch { back.animateTo(0f, policy.movement(Spring.Flight)) }
      launch { slide.animateTo(Offset.Zero, policy.movement(Spring.Flight)) }
      if (speed != Offset.Zero && !policy.reduced) launch { drag.animateDecay(speed, exponentialDecay(2.2f)) }
      if (policy.reduced) policy.fading { appear.animateTo(0f, policy.fade()) }
      else flight.animateTo(0f, policy.movement(Spring.Flight), -(hypot(speed.x, speed.y) / 2400f / density).coerceAtMost(4f) * UNIT)
      end()
    }
  }

  private fun end() {
    play.cards?.hidden = null
    stage.closed(play)
  }

  /** The photo flies to its own place, or, where that cannot be seen, the player goes away over it. */
  fun toTimeline(shot: Shot, refused: () -> Unit) {
    if (closing) return
    closing = true
    closeJob = scope.launch {
      val visit = stage.actions.toTimeline(shot.details)
      if (visit == null) {
        closing = false
        return@launch refused()
      }
      play.cards?.hidden = null
      cell = inside(visit.tile())
      flying = shot
      tile = visit.takeIf { cell != null }
      tile?.hide(true)
      try {
        if (policy.reduced) policy.fading { appear.animateTo(0f, policy.fade()) } else flight.animateTo(0f, policy.movement(Spring.Flight))
      } finally {
        tile?.hide(false)
      }
      end()
    }
  }

  /** A finger is on it while it goes home. False when it goes to a tile, which it cannot be taken from. */
  fun caught(): Boolean {
    if (tile != null) return false
    closeJob?.cancel()
    closing = false
    scope.launch { drag.stop() }
    scope.launch { flight.stop() }
    return true
  }

  fun settle(speed: Offset) {
    scope.launch { flight.animateTo(UNIT, policy.movement(Spring.Flight)) }
    scope.launch { drag.animateTo(Offset.Zero, policy.movement(Spring.Recoil), speed) }
  }

  suspend fun pull(progress: Float) {
    val p = BackCurve.transform(progress)
    if (policy.reduced) back.snapTo(p) else flight.snapTo((1f - .3f * p) * UNIT)
  }

  fun recoil() {
    scope.launch { flight.animateTo(UNIT, policy.movement(Spring.Recoil)) }
    scope.launch { back.animateTo(0f, policy.movement(Spring.Recoil)) }
  }

  private companion object {
    const val UNIT = 1000f
    const val WAIT_MS = 1_500L
  }
}

/**
 * Over everything while a memory or a recap is open. [onCovers]: what is beneath is not seen. [covered]: something of the app's lies over it, so it
 * stands still.
 */
@Composable
fun MemoryPlayer(stage: MemoryStage, modifier: Modifier = Modifier, covered: Boolean = false, onCovers: (Boolean) -> Unit = {}) {
  Missing(stage)
  stage.recap?.let { open -> key(open) { RecapPlayer(stage, open, covered, modifier, onCovers) } }
  val play = stage.play ?: return
  key(play) { Player(stage, play, covered, modifier, onCovers) }
}

/** A link led to nothing. */
@Composable
private fun Missing(stage: MemoryStage) {
  if (!stage.isMissing) return
  val toasts = remember { SnackbarHostState() }
  val text = tr(S.memories_not_found)
  LaunchedEffect(Unit) {
    toasts.showSnackbar(text)
    stage.isMissing = false
  }
  Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = 98.dp), Alignment.BottomCenter) {
    ToastHost(toasts, Modifier.testTag("memory-missing"))
  }
}

@Composable
private fun Player(stage: MemoryStage, play: MemoryPlay, covered: Boolean, modifier: Modifier, onCovers: (Boolean) -> Unit) {
  val scope = rememberCoroutineScope()
  val policy = LocalMotionPolicy.current
  val haptics = LocalHaptics.current
  val view = LocalView.current
  val density = LocalDensity.current.density
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  // The buttons are 48 high, 14 above the bar, and the title is higher.
  val foot = WindowInsets.safeDrawing.getBottom(LocalDensity.current) + FOOT * density
  val words = rememberWords()
  val online by stage.online.collectAsStateWithLifecycle()
  val state = remember(policy) { PlayerState(play, stage, scope, policy) }
  var muted by rememberSaveable { mutableStateOf(false) }
  state.direction = if (rtl) -1 else 1
  state.covered = covered
  val tell by rememberUpdatedState(onCovers)

  // The place it opens from is known once it has one itself, which is in the first frame.
  var placed by remember { mutableStateOf(false) }
  LaunchedEffect(state, placed) {
    if (!placed) return@LaunchedEffect
    state.findCell()
    state.enter()
  }
  LaunchedEffect(state) { snapshotFlow { state.isSolid }.collect { tell(it) } }
  DisposableEffect(Unit) {
    onDispose {
      tell(false)
      play.cards?.hidden = null
    }
  }
  LaunchedEffect(state, play.at) { state.followCard() }
  Immersed(state)
  Loading(state, online)
  LaunchedEffect(state) { state.clock() }
  val access = LocalAccessibilityManager.current
  val context = LocalContext.current
  LaunchedEffect(state) {
    // Whoever finds the buttons by ear, or needs longer to reach them, keeps them.
    val isHeard = context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
    state.tidy(if (isHeard) Long.MAX_VALUE else access?.calculateRecommendedTimeoutMillis(TOP_STAYS_MS, containsControls = true) ?: TOP_STAYS_MS)
  }

  OnBackGesture(BackLayer.Viewer) { events ->
    // A second back while it is on its way home must not leave the app.
    if (state.closing) return@OnBackGesture events.collect { }
    if (state.picking != null) {
      events.collect { }
      state.picking = null
      return@OnBackGesture
    }
    try {
      events.collect { state.pull(it.progress) }
    } catch (e: CancellationException) {
      state.recoil()
      throw e
    }
    state.close()
  }

  val focus = remember { FocusRequester() }
  LaunchedEffect(Unit) { focus.requestFocus() }
  val reel = state.now
  val next = tr(S.memories_next_photo)
  val previous = tr(S.memories_previous_photo)
  val nextMemory = tr(S.next_memory)
  val previousMemory = tr(S.previous_memory)
  val playing = tr(if (state.paused) S.play_memories else S.pause_memories)
  val close = tr(S.close)
  val label = if (reel == null) tr(S.memories_all_caught_up) else {
    val place = tr(S.memories_photo_of, "index" to reel.at + 1, "count" to reel.slides.size)
    (listOf(words.title(reel.memory, reel.shot.details), place) + words.line(reel.slide)).joinToString(", ")
  }
  val pane = tr(S.memories)
  // The bars may tell their size after the first frame.
  LaunchedEffect(state, foot) { if (placed) state.fit(state.size, foot) }
  Box(
    modifier.fillMaxSize().graphicsLayer { alpha = state.appear.value }
      .onGloballyPositioned {
        state.fit(Size(it.size.width.toFloat(), it.size.height.toFloat()), foot)
        state.origin = it.positionInWindow()
        placed = true
      }
      .testTag("memory-player")
      .semantics {
        paneTitle = pane
        contentDescription = label
        liveRegion = LiveRegionMode.Polite
        customActions = listOf(
          CustomAccessibilityAction(next) { state.step(1); true },
          CustomAccessibilityAction(previous) { state.step(-1); true },
          CustomAccessibilityAction(nextMemory) { state.memory(1); true },
          CustomAccessibilityAction(previousMemory) { state.memory(-1); true },
          CustomAccessibilityAction(playing) { state.paused = !state.paused; true },
          CustomAccessibilityAction(close) { state.close(); true },
        )
      }
      .onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        state.wake()
        when (event.key) {
          Key.DirectionRight -> state.step(state.direction)
          Key.DirectionLeft -> state.step(-state.direction)
          Key.PageDown -> state.memory(1)
          Key.PageUp -> state.memory(-1)
          Key.MediaPlayPause, Key.K -> state.paused = !state.paused
          Key.Escape -> if (state.picking != null) state.picking = null else state.close()
          else -> return@onPreviewKeyEvent false
        }
        true
      }
      .focusRequester(focus).focusable()
      .playerGestures(state, rtl) { haptics.play(it) },
  ) {
    Stage(state, rtl)
    if (reel != null) key(play.at, reel.shot) {
      val shot = reel.shot
      if (!reel.slide.isShared && (shot.isFilm || shot.details.isMotion)) ClipView(state, shot, muted) { state.step(1, auto = true) }
    }
    val beside = rememberBeside(state)
    for (k in play.at - 1..play.at + 1) if (k in 0..play.memories.size && (k == play.at || k in beside)) key(k) {
      val here = k == play.at
      Box(
        Modifier.fillMaxSize().graphicsLayer {
          val off = k - play.at
          val slide = state.slide.value
          // One that is not seen is not touched either.
          translationX = if (slide.x != 0f) state.shift(off, slide.x * state.direction / size.width) * size.width * state.direction else if (slide.y == 0f) 2f * off * size.width else 0f
          translationY = if (slide.y != 0f) state.shift(off, slide.y / size.height) * size.height else 0f
          // The page underneath takes its writing away before the other page reaches it.
          val lower = abs(slide.x) / size.width + abs(slide.y) / size.height
          val dragged = (state.drag.value.getDistance() / (60 * density)).coerceIn(0f, 1f)
          val ahead = slide.x * state.direction + slide.y < 0f
          val writing = if (off < 0) (3f * (1 - lower)).coerceIn(0f, 1f) else if (off == 0 && ahead) (3f * lower).coerceIn(0f, 1f) else 0f
          alpha = if (off != 0 && (slide == Offset.Zero || ahead != off > 0)) 0f
          else (1 - writing) * ((state.open - .72f) / .28f).coerceIn(0f, 1f) * (1 - state.quiet.value) * (1 - dragged) * (1 - state.back.value)
        }.then(if (here) Modifier else Modifier.clearAndSetSemantics { }),
      ) {
        if (k == play.memories.size || state.restarting && k == play.at + 1) {
          Epilogue(play, stage.pictures, here, { haptics.play(Haptic.Tick); state.restart() }) { state.close() }
        } else {
          play.reel(k)?.let { Chrome(state, it, words, here, muted, online, onMute = { muted = !muted }) }
        }
      }
    }
  }
  LaunchedEffect(view) { view.requestApplyInsets() }
}

/**
 * The writing of the memories beside the current one, for when a finger brings them. Made and taken away only while nothing moves, and not
 * two in one frame: it is the most work there is here.
 */
@Composable
private fun rememberBeside(m: PlayerState): Set<Int> {
  var beside by remember(m) { mutableStateOf(setOf(m.play.at)) }
  LaunchedEffect(m) {
    snapshotFlow { if (m.landed && m.isStill) m.play.at else -1 }.collectLatest { at ->
      if (at < 0) return@collectLatest
      for (k in listOf(at, at + 1, at - 1)) if (k !in beside) {
        // After what else is done on landing.
        repeat(4) { withFrameNanos { } }
        beside = beside + k
      }
      withFrameNanos { }
      beside = setOf(at, at + 1, at - 1)
    }
  }
  return beside
}

/** Light writing on the bars, an awake screen while it plays, and nothing while nobody looks. */
@Composable
private fun Immersed(state: PlayerState) {
  val context = LocalContext.current
  val view = LocalView.current
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  // Over everything: the bars stand on the dark player, whatever page is beneath.
  LightBarIcons(navigation = true)
  DisposableEffect(state) {
    // With a screen reader nothing runs away.
    if (context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true) state.paused = true
    state.inFront = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    val seen = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_PAUSE) state.inFront = false
      if (event == Lifecycle.Event.ON_RESUME) state.inFront = true
    }
    lifecycle.addObserver(seen)
    onDispose {
      lifecycle.removeObserver(seen)
      view.keepScreenOn = false
    }
  }
  LaunchedEffect(state) { snapshotFlow { !state.paused && state.inFront && !state.closing && state.now != null }.collect { view.keepScreenOn = it } }
}

/** What is shown next is loaded before it is needed, but nothing is decoded while something flies. */
@Composable
private fun Loading(state: PlayerState, online: Boolean) {
  val play = state.play
  val side = remember(state.size) { minOf(state.size.width, state.size.height).toInt().coerceIn(1, 1440) }
  LaunchedEffect(state, play.at, state.now?.slide, online, side) {
    val reel = state.now ?: return@LaunchedEffect
    if (side <= 1) return@LaunchedEffect
    snapshotFlow { state.open > .99f && state.slide.value == Offset.Zero }.first { it }
    if (state.closing) return@LaunchedEffect
    // However fast the taps come, there is at least a small picture.
    launch {
      // A swipe can bring either neighbour at any time.
      for (shot in listOfNotNull(play.reel(play.at + 1)?.shot, play.reel(play.at - 1)?.shot) + reel.shots.drop(play.photo).take(SMALL) + reel.shots.take(play.photo).takeLast(SMALL / 2)) shot.loadSmall()
    }
    for (shot in reel.slide.shots) launch { shot.sharpen(side, state.policy) }
    val ahead = play.ahead(AHEAD)
    for (shot in ahead) shot.load(side)
    val before = play.before()?.shots.orEmpty()
    for (shot in before) if (shot.sharp == null) shot.load(side)
    val keep = (ahead + reel.slide.shots + before + state.out?.shots.orEmpty()).toSet()
    play.loaded().forEach { if (it !in keep) it.drop() }
  }
}

/** What the photos of a collage leave free above the bar, in dp. */
private const val FOOT = 92f

/** The marks and the buttons above stay this long after the last touch: as in Google Photos, and on iOS. */
private const val TOP_STAYS_MS = 2_000L

private const val AHEAD = 2
private const val SMALL = 4

/** Taps at the sides and the middle, holding, sideways to another memory, up to the next, down into the card. */
private fun Modifier.playerGestures(m: PlayerState, rtl: Boolean, haptic: (Haptic) -> Unit): Modifier = pointerInput(m, rtl) {
  val scope = m.scope
  val play = m.play
  awaitEachGesture {
    // Before the buttons see it: any touch keeps those above, and one where they were, when they are gone, is not theirs.
    val early = awaitFirstDown(requireUnconsumed = false, PointerEventPass.Initial)
    val hasWoken = !m.isTopShown && early.position.y < m.topEnd
    m.wake()
    if (hasWoken) early.consume()
    val first = if (hasWoken) early else awaitPointerEvent().changes.firstOrNull { it.id == early.id && !it.isConsumed } ?: return@awaitEachGesture
    // Beside the choices: only they go.
    if (m.picking != null) {
      m.picking = null
      do {
        val event = awaitPointerEvent()
        event.changes.forEach { it.consume() }
      } while (event.changes.any { it.pressed })
      return@awaitEachGesture
    }
    val caught = m.closing
    if (caught && !m.caught()) return@awaitEachGesture
    m.touching = true
    scope.launch { m.slide.stop() }
    var mode = if (caught) Mode.Down else if (m.slide.value.y != 0f) Mode.Up else if (m.slide.value.x != 0f) Mode.Sideways else Mode.Unknown
    val w = size.width.toFloat()
    val h = size.height.toFloat()
    val dir = m.direction
    val atEnd = play.isAtEnd
    var total = Offset.Zero
    var held = false
    val speed = VelocityTracker()
    var isWhole = false
    try {
      while (true) {
        val event = if (mode == Mode.Unknown && !held && !atEnd) withTimeoutOrNull(HOLD_MS) { awaitPointerEvent() } else awaitPointerEvent()
        if (event == null) {
          held = true
          scope.launch { m.policy.fading { m.quiet.animateTo(1f, m.policy.fade(Duration.Quick)) } }
          continue
        }
        if (event.changes.none { it.pressed }) {
          // The system takes a finger away as one that was lifted elsewhere.
          isWhole = event.changes.none { it.isConsumed }
          break
        }
        val p = event.changes.firstOrNull { it.id == first.id } ?: event.changes.first()
        val d = event.calculatePan()
        total += d
        speed.addPosition(p.uptimeMillis, p.position)
        if (mode == Mode.Unknown && total.getDistance() > viewConfiguration.touchSlop) {
          mode = if (abs(total.x) > abs(total.y)) Mode.Sideways else if (total.y > 0) Mode.Down else Mode.Up
          if (mode != Mode.Down) play.rewind(play.at + 1)
          if (mode == Mode.Sideways) play.rewind(play.at - 1)
        }
        if (mode != Mode.Unknown) event.changes.forEach { it.consume() }
        when (mode) {
          Mode.Unknown -> Unit
          Mode.Down -> scope.launch { m.drag.snapTo(m.drag.value + d / m.open.coerceIn(.3f, 1f)) }
          Mode.Sideways -> scope.launch {
            val to = m.slide.value.x + d.x
            val stuck = to * dir > 0 && play.at == 0 || to * dir < 0 && atEnd
            m.slide.snapTo(Offset(if (stuck) m.slide.value.x + d.x * RUBBER else to.coerceIn(-w, w), 0f))
          }
          Mode.Up -> scope.launch {
            val to = m.slide.value.y + d.y
            m.slide.snapTo(Offset(0f, if (atEnd) m.slide.value.y + d.y * .5f else to.coerceIn(-h, if (play.at > 0) h else 0f)))
          }
        }
      }
    } finally {
      m.touching = false
      // Nothing of it happened.
      if (!isWhole && !m.closing) {
        m.settle(Offset.Zero)
        scope.launch { m.slide.animateTo(Offset.Zero, m.policy.movement(Spring.ChromeOut)) }
      }
      if (held) scope.launch { m.policy.fading { m.quiet.animateTo(0f, m.policy.fade(Duration.Quick)) } }
    }
    if (!isWhole) return@awaitEachGesture
    val v = speed.calculateVelocity().let { if (it.x.isFinite() && it.y.isFinite()) Offset(it.x, it.y) else Offset.Zero }
    when (mode) {
      Mode.Unknown -> if (!held && !atEnd) {
        // Where the buttons were, somebody looks for them: a tap there only brings them back.
        if (hasWoken) return@awaitEachGesture
        haptic(Haptic.Tick)
        val isBack = if (rtl) first.position.x > w * 2 / 3 else first.position.x < w / 3
        m.step(if (isBack) -1 else 1)
      }
      Mode.Down -> if (m.drag.value.y > h * .12f || v.y > FLING * density || caught && m.open < .4f) {
        haptic(Haptic.End)
        m.close(v, density)
      } else m.settle(v)
      Mode.Sideways -> {
        val x = m.slide.value.x
        val aim = (x + v.x * .14f) * dir
        val by = if (aim < -w * .3f && x * dir < 0 && !atEnd) 1 else if (aim > w * .3f && x * dir > 0 && play.at > 0) -1 else 0
        if (by != 0) {
          haptic(Haptic.Tick)
          m.go(play.at + by, Offset(w * by * dir, 0f), Offset(v.x, 0f))
        } else scope.launch { m.slide.animateTo(Offset.Zero, m.policy.movement(Spring.ChromeOut), Offset(v.x, 0f)) }
      }
      Mode.Up -> {
        val y = m.slide.value.y
        if (atEnd && (y < -70 * density || v.y < -FLING * density)) {
          haptic(Haptic.End)
          m.close()
        } else if (!atEnd && y + v.y * .14f < -h * .22f && y < 0) {
          haptic(Haptic.Tick)
          m.go(play.at + 1, Offset(0f, h), Offset(0f, v.y))
        } else scope.launch { m.slide.animateTo(Offset.Zero, m.policy.movement(Spring.ChromeOut), Offset(0f, v.y)) }
      }
    }
  }
}

private enum class Mode { Unknown, Down, Sideways, Up }

private const val HOLD_MS = 220L
private const val RUBBER = .32f

/** In dp a second. */
private const val FLING = 450f
