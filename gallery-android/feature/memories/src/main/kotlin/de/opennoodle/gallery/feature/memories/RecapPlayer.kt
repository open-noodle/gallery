package de.opennoodle.gallery.feature.memories

import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.opennoodle.gallery.core.api.Recap
import de.opennoodle.gallery.core.api.RecapPage
import de.opennoodle.gallery.core.api.RecapPhoto
import de.opennoodle.gallery.ui.design.components.EmptyState
import de.opennoodle.gallery.ui.design.components.FittingText
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.ToastHost
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.LightBarIcons
import de.opennoodle.gallery.ui.design.shell.OnBackGesture
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.motion.BackCurve
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MEMORY_STAY_MILLIS
import de.opennoodle.gallery.ui.motion.MotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import de.opennoodle.gallery.ui.music.RecapMusicSheet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs

/** How it comes and goes: it fades in over the page, a finger pulls it down, and a back gesture makes it smaller. */
private class RecapWay(private val stage: MemoryStage, private val open: OpenRecap, private val scope: CoroutineScope, private val policy: MotionPolicy) {
  val appear = Animatable(0f)

  /** In pixels. */
  val pull = Animatable(0f)
  val back = Animatable(0f)
  var isClosing by mutableStateOf(false)
    private set

  /** Nothing beneath it is seen. */
  val isSolid get() = appear.value == 1f && pull.value == 0f && back.value == 0f && !isClosing

  suspend fun enter() = policy.fading { appear.animateTo(1f, policy.fade()) }

  fun close() {
    if (isClosing) return
    isClosing = true
    scope.launch {
      policy.fading { appear.animateTo(0f, policy.fade()) }
      stage.closed(open)
    }
  }

  fun follow(by: Float) {
    scope.launch { pull.snapTo((pull.value + by).coerceAtLeast(0f)) }
  }

  fun settle() {
    scope.launch { pull.animateTo(0f, policy.movement(Spring.Recoil)) }
    scope.launch { back.animateTo(0f, policy.movement(Spring.Recoil)) }
  }
}

/** A recap over everything, page after page. */
@Composable
internal fun RecapPlayer(stage: MemoryStage, open: OpenRecap, covered: Boolean, modifier: Modifier, onCovers: (Boolean) -> Unit) {
  val scope = rememberCoroutineScope()
  val policy = LocalMotionPolicy.current
  val words = rememberRecapWords(open.year)
  val way = remember(policy) { RecapWay(stage, open, scope, policy) }
  val tell by rememberUpdatedState(onCovers)
  var recap by remember { mutableStateOf<Recap?>(null) }
  var hasFailed by remember { mutableStateOf(false) }
  var attempt by remember { mutableIntStateOf(0) }
  LaunchedEffect(attempt) {
    hasFailed = false
    // One without a page is of a server so new that this app knows none of them.
    recap = stage.recaps.recaps.recap(open.year)?.takeIf { it.pages.isNotEmpty() }
    hasFailed = recap == null
  }
  LaunchedEffect(way) { way.enter() }
  LaunchedEffect(way) { snapshotFlow { way.isSolid }.collect { tell(it) } }
  DisposableEffect(Unit) { onDispose { tell(false) } }
  OnBackGesture(BackLayer.Viewer) { events ->
    // A second back while it goes must not leave the app.
    if (way.isClosing) return@OnBackGesture events.collect { }
    try {
      events.collect { way.back.snapTo(BackCurve.transform(it.progress)) }
    } catch (e: CancellationException) {
      way.settle()
      throw e
    }
    way.close()
  }
  Box(
    modifier.fillMaxSize().graphicsLayer {
      alpha = way.appear.value
      translationY = way.pull.value
      scaleX = 1 - .1f * way.back.value
      scaleY = scaleX
    }.testTag("recap-player").semantics { paneTitle = words.title() }.background(Color.Black),
    Alignment.Center,
  ) {
    val found = recap
    if (found != null) Pages(stage, open, found, words, way, covered) else {
      LightBarIcons(navigation = true)
      // Nothing beneath it is touched.
      Box(Modifier.fillMaxSize().pointerInput(Unit) { awaitEachGesture { awaitFirstDown().consume() } })
      if (hasFailed) Failed { attempt++ } else {
        val loading = tr(S.loading)
        CircularProgressIndicator(Modifier.testTag("recap-loading").semantics { contentDescription = loading }, OnPhoto.content)
      }
      Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(6.dp)) {
        RoundButton(Icons.Close, tr(S.close), "recap-close", tint = OnPhoto.content) { way.close() }
      }
    }
  }
}

/** It is as dark as the player, whatever the theme. */
@Composable
private fun Failed(onRetry: () -> Unit) = MaterialTheme(darkColorScheme(), MaterialTheme.shapes, MaterialTheme.typography) {
  CompositionLocalProvider(LocalContentColor provides OnPhoto.content) {
    EmptyState(Icons.CloudOff, tr(S.timeline_unreachable_title), null, Modifier.testTag("recap-failed"), tr(S.retry), "recap-retry", onRetry)
  }
}

@Composable
private fun Pages(stage: MemoryStage, open: OpenRecap, recap: Recap, words: RecapWords, way: RecapWay, covered: Boolean) {
  val scope = rememberCoroutineScope()
  val policy = LocalMotionPolicy.current
  val haptics = LocalHaptics.current
  val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val music = remember { stage.recaps.music() }
  val play = remember(recap) { RecapPlay(recap.pages.size, open.page) { music.stay(MEMORY_STAY_MILLIS.toFloat()) } }
  val toasts = remember { SnackbarHostState() }
  var isSharing by remember { mutableStateOf(false) }
  play.isCovered = covered || isSharing || way.isClosing
  LaunchedEffect(play) { snapshotFlow { play.page }.collect { open.page = it } }
  LaunchedEffect(play) { play.run() }
  LaunchedEffect(play) { snapshotFlow { play.isSilent }.collect(music::pause) }
  LaunchedEffect(music, music.chosen) { music.play() }
  DisposableEffect(music) { onDispose(music::close) }
  Attention(play)
  val page = recap.pages[play.page]
  LaunchedEffect(play.page) { for (photo in recap.pages.getOrNull(play.page + 1)?.let(recap::large).orEmpty()) stage.pictures.loadFull(photo.details, AHEAD_SIDE) }

  val notShared = tr(S.recap_save_failed)
  fun share() {
    if (isSharing) return
    isSharing = true
    scope.launch {
      val poster = RecapPoster(recap, words, isRtl).file(stage.pictures)
      if (poster == null || !stage.recaps.share(poster, "recap-${recap.year ?: "all-time"}.jpg")) {
        haptics.play(Haptic.Reject)
        isSharing = false
        toasts.showSnackbar(notShared)
      }
      isSharing = false
    }
  }

  val focus = remember { FocusRequester() }
  LaunchedEffect(Unit) { focus.requestFocus() }
  val next = tr(S.next)
  val previous = tr(S.previous)
  val playing = tr(if (play.isPaused) S.play else S.pause)
  val close = tr(S.close)
  BoxWithConstraints(Modifier.fillMaxSize(), Alignment.Center) {
    // On a tablet a page is as wide as a large phone, as on the web.
    val isWhole = maxWidth <= WIDEST
    val ink = RecapInk.ink(page)
    val isDark = !isWhole || !RecapInk.isLight(page)
    LightBarIcons(isDark, isDark)
    Box(
      Modifier.widthIn(max = WIDEST).fillMaxSize()
        .onPreviewKeyEvent { event ->
          if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
          when (event.key) {
            Key.DirectionRight -> play.go(if (isRtl) -1 else 1)
            Key.DirectionLeft -> play.go(if (isRtl) 1 else -1)
            Key.MediaPlayPause, Key.K -> play.isPaused = !play.isPaused
            Key.Escape -> way.close()
            else -> return@onPreviewKeyEvent false
          }
          true
        }
        .focusRequester(focus).focusable()
        .turns(play, way, isRtl) { haptics.play(it) },
    ) {
      key(play.page) {
        RecapPageView(
          recap, page, words, stage.pictures, stage.recaps,
          Modifier.testTag("recap-page:${page.wire}").semantics(mergeDescendants = true) {
            liveRegion = LiveRegionMode.Polite
            customActions = listOf(
              CustomAccessibilityAction(next) { play.go(1); true },
              CustomAccessibilityAction(previous) { play.go(-1); true },
              CustomAccessibilityAction(playing) { play.isPaused = !play.isPaused; true },
              CustomAccessibilityAction(close) { way.close(); true },
            )
          },
        ) { if (policy.reduced) 1f else 1.02f + .1f * play.progress }
      }
      Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 8.dp)) {
        Marks(play, ink, isRtl)
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp)) {
          RoundButton(Icons.Close, close, "recap-close", tint = ink) { way.close() }
          Spacer(Modifier.weight(1f))
          if (music.tracks.isNotEmpty()) {
            RoundButton(if (music.chosen == null) Icons.NoMusic else Icons.Music, tr(S.recap_music), "recap-music", tint = ink) { play.isChoosing = true }
          }
          if (!play.isLast) RoundButton(if (play.isPaused) MemoryIcons.Play else MemoryIcons.Pause, playing, "recap-pause", tint = ink) { play.isPaused = !play.isPaused }
        }
        Spacer(Modifier.weight(1f))
        ToastHost(toasts, onPhoto = true)
        if (play.isLast) Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp), Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
          if (page == RecapPage.Poster && recap.spread(1).isNotEmpty()) Pill(tr(S.recap_save_poster), "recap-save", Modifier.weight(1f, fill = false), ::share)
          Pill(tr(S.recap_all_recaps), "recap-all", Modifier.weight(1f, fill = false)) { way.close() }
        }
      }
    }
  }
  if (play.isChoosing) RecapMusicSheet(music) { play.isChoosing = false }
}

/** One mark for each page, full when it was seen. */
@Composable
private fun Marks(play: RecapPlay, ink: Color, isRtl: Boolean) {
  Canvas(Modifier.padding(horizontal = 14.dp).fillMaxWidth().height(4.dp).testTag("recap-marks")) {
    val gap = minOf(4.dp.toPx(), size.width / play.count * .4f)
    val width = (size.width - gap * (play.count - 1)) / play.count
    val round = CornerRadius(minOf(size.height, width) / 2)
    for (k in 0 until play.count) {
      val x = k * (width + gap)
      val left = if (isRtl) size.width - x - width else x
      drawRoundRect(ink.copy(.3f), Offset(left, 0f), Size(width, size.height), round)
      val filled = width * play.fill(k)
      if (filled > 0f) drawRoundRect(ink, Offset(if (isRtl) left + width - filled else left, 0f), Size(filled, size.height), round)
    }
  }
}

@Composable
private fun Pill(text: String, tag: String, modifier: Modifier, onClick: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  Box(
    modifier.height(48.dp).testTag(tag).focusRing(source, CircleShape).pressed(source, Press.Control).clip(CircleShape).background(Color.Black.copy(.35f))
      .clickable(source, null, role = Role.Button, onClick = onClick).padding(horizontal = 20.dp),
    Alignment.Center,
  ) { FittingText(text, MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), { OnPhoto.content }, Modifier.fillMaxHeight()) }
}

/** An awake screen while it plays, nothing while nobody looks, and with a screen reader nothing runs away. */
@Composable
private fun Attention(play: RecapPlay) {
  val context = LocalContext.current
  val view = LocalView.current
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  DisposableEffect(play) {
    play.isHeard = context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
    play.isAway = !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    val seen = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_PAUSE) play.isAway = true
      if (event == Lifecycle.Event.ON_RESUME) play.isAway = false
    }
    lifecycle.addObserver(seen)
    onDispose {
      lifecycle.removeObserver(seen)
      view.keepScreenOn = false
    }
  }
  LaunchedEffect(play) { snapshotFlow { play.isRunning || play.isHeld }.collect { view.keepScreenOn = it } }
}

private suspend fun RecapPlay.run() {
  while (true) {
    snapshotFlow { isRunning }.first { it }
    var last = 0L
    while (isRunning) {
      val now = withFrameNanos { it }
      if (last != 0L) tick((now - last) / 1e6f)
      last = now
    }
  }
}

/** The large photos of a page. */
private fun Recap.large(page: RecapPage): List<RecapPhoto> = when (page) {
  RecapPage.First -> listOf(firstPhoto)
  RecapPage.BusiestDay -> listOf(busiestDay?.photo)
  RecapPage.Furthest -> listOf(furthest?.photo)
  RecapPage.Pair -> listOf(pair?.photo)
  RecapPage.Group -> listOf(biggestGroup?.photo)
  RecapPage.Ends -> listOf(firstPhoto, lastPhoto)
  RecapPage.Milestones -> milestones.takeLast(5).map { it.photo }
  else -> emptyList()
}.filterNotNull()

/** A tap turns the page, back from where reading begins. A finger that stays holds it, and one that pulls down closes it. */
private fun Modifier.turns(play: RecapPlay, way: RecapWay, isRtl: Boolean, haptic: (Haptic) -> Unit): Modifier = pointerInput(play, way, isRtl) {
  awaitEachGesture {
    val first = awaitFirstDown()
    play.isHeld = true
    var total = Offset.Zero
    var last = first.uptimeMillis
    var isPulled = false
    var isWhole = false
    try {
      while (true) {
        val event = awaitPointerEvent()
        last = event.changes.maxOf { it.uptimeMillis }
        if (event.changes.none { it.pressed }) {
          isWhole = event.changes.none { it.isConsumed }
          break
        }
        val by = event.calculatePan()
        total += by
        if (!isPulled && total.y > viewConfiguration.touchSlop && total.y > abs(total.x)) isPulled = true
        if (isPulled) {
          event.changes.forEach { it.consume() }
          way.follow(by.y)
        }
      }
    } finally {
      play.isHeld = false
      if (!isWhole) way.settle()
    }
    if (!isWhole) return@awaitEachGesture
    if (isPulled) {
      if (total.y > size.height * CLOSE_AT) {
        haptic(Haptic.End)
        way.close()
      } else way.settle()
    } else if (last - first.uptimeMillis < HOLD_MS && total.getDistance() <= viewConfiguration.touchSlop) {
      haptic(Haptic.Tick)
      val share = first.position.x / size.width.coerceAtLeast(1)
      play.go(if ((if (isRtl) 1 - share else share) < 1f / 3) -1 else 1)
    }
  }
}

private val WIDEST = 520.dp
private const val AHEAD_SIDE = 1080
private const val CLOSE_AT = .12f
private const val HOLD_MS = 220L
