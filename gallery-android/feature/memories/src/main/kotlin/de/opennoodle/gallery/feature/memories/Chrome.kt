package de.opennoodle.gallery.feature.memories

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.heightIn
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.ToastHost
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import de.opennoodle.gallery.ui.music.RecapMusic
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

@Composable
internal fun Chrome(m: PlayerState, reel: Reel, words: MemoryWords, here: Boolean, muted: Boolean, online: Boolean, music: RecapMusic, onMute: () -> Unit) {
  val shot = reel.shot
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val toasts = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()
  // In a few frames, while it is not yet seen: all of it at once is a frame that is missed.
  var parts by remember { mutableIntStateOf(0) }
  LaunchedEffect(Unit) {
    while (parts < PARTS) {
      withFrameNanos { }
      parts++
    }
  }
  Box(Modifier.fillMaxSize()) {
    Box(Modifier.fillMaxWidth().height(170.dp).background(Brush.verticalGradient(listOf(OnPhoto.scrim, Color.Transparent))))
    Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(top = 8.dp)) {
      Canvas(Modifier.padding(horizontal = 14.dp).fillMaxWidth().height(3.dp).testTag("memory-progress")) { progress(reel, rtl) }
      Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        RoundButton(Icons.Back, tr(S.back), "memory-close", tint = OnPhoto.content) { m.close() }
        Spacer(Modifier.weight(1f))
        if (!online) OfflineMark()
        if (shot.isFilm && !shot.noClip) RoundButton(if (muted) MemoryIcons.Muted else MemoryIcons.Sound, tr(if (muted) S.media_chrome_unmute else S.media_chrome_mute), "memory-sound", tint = OnPhoto.content, onClick = onMute)
        if (music.tracks.isNotEmpty()) RoundButton(if (music.chosen == null) Icons.NoMusic else Icons.Music, tr(S.recap_music), "memory-music", tint = OnPhoto.content) { m.choosing = true }
        RoundButton(if (m.paused) MemoryIcons.Play else MemoryIcons.Pause, tr(if (m.paused) S.play_memories else S.pause_memories), "memory-pause", tint = OnPhoto.content) { m.paused = !m.paused }
      }
    }
    if (parts >= 1) Foot(m, reel, words, here, online, toasts, parts >= PARTS, Modifier.align(Alignment.BottomCenter)) {
      toasts.currentSnackbarData?.dismiss()
      scope.launch { toasts.showSnackbar(it) }
    }
  }
}

private fun DrawScope.progress(reel: Reel, rtl: Boolean) {
  val n = reel.shots.size
  val gap = min((if (n > 16) 2f else 4f) * density, size.width / n * .4f)
  val bw = (size.width - gap * (n - 1)) / n
  val r = CornerRadius(min(size.height, bw) / 2)
  for (k in 0 until n) {
    val x = k * (bw + gap)
    val left = if (rtl) size.width - x - bw else x
    val f = if (k < reel.at) 1f else if (k > reel.at) 0f else reel.shots[k].t.coerceIn(0f, 1f)
    drawRoundRect(Color.White.copy(.34f), Offset(left, 0f), Size(bw, size.height), r)
    if (f > 0f) {
      val filled = max(bw * f, min(size.height, bw))
      drawRoundRect(Color.White, Offset(if (rtl) left + bw - filled else left, 0f), Size(filled, size.height), r)
    }
  }
}

/** The title, the day and the place of this photo, and what can be done with it. Beside each other where there is room. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Foot(m: PlayerState, reel: Reel, words: MemoryWords, here: Boolean, online: Boolean, toasts: SnackbarHostState, isWhole: Boolean, modifier: Modifier, say: (String) -> Unit) {
  val shot = reel.shot
  val policy = LocalMotionPolicy.current
  Column(
    modifier.fillMaxWidth().background(Brush.verticalGradient(0f to Color.Transparent, .5f to OnPhoto.scrim.copy(alpha = .42f), 1f to OnPhoto.scrim.copy(alpha = .72f)))
      .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)).padding(start = 20.dp, end = 8.dp, top = 70.dp, bottom = 14.dp),
  ) {
    ToastHost(toasts, Modifier.padding(end = 12.dp), onPhoto = true)
    FlowRow(Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.Bottom) {
      Column(Modifier.weight(1f).padding(end = 8.dp, bottom = 6.dp).heightIn(min = 48.dp)) {
        Text(
          words.title(reel.memory, shot.details), Modifier.semantics { heading() }, color = OnPhoto.content, style = MaterialTheme.typography.headlineMedium,
          maxLines = 3, overflow = TextOverflow.Ellipsis,
        )
        AnimatedContent(
          shot, Modifier.padding(top = 3.dp), { fadeIn(policy.fade(Duration.Base)) togetherWith fadeOut(policy.fade(Duration.Base)) using null }, label = "line",
        ) { one ->
          val note = if (one.isFilm && one.noClip) "\n" + tr(S.memories_video_needs_server) else ""
          Text(
            listOfNotNull(words.date(one.details), one.photo.city).joinToString(" · ") + note,
            color = OnPhoto.content.copy(.86f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 3, overflow = TextOverflow.Ellipsis,
          )
        }
      }
      if (isWhole) Actions(m, shot, here, online, say) else Spacer(Modifier.size(162.dp, 48.dp))
    }
  }
}

@Composable
private fun Actions(m: PlayerState, shot: Shot, here: Boolean, online: Boolean, say: (String) -> Unit) {
  val haptics = LocalHaptics.current
  val policy = LocalMotionPolicy.current
  val scope = rememberCoroutineScope()
  val photo = shot.details
  // What is offered depends on the server.
  val offers = remember(photo, online, m.stage) { m.stage.actions.offered(photo) }
  val pop = remember { Animatable(1f) }
  var busy by remember(photo) { mutableStateOf(false) }
  val refused = tr(S.errors_something_went_wrong)
  val nowhere = tr(S.memories_not_in_timeline)
  val notShared = tr(S.memories_cannot_share)
  Row(Modifier.then(if (here) Modifier else Modifier.clearAndSetSemantics { })) {
    offers[MemoryAction.Favorite]?.let { offer ->
      val isFavorite = m.isFavorite(photo)
      Action(
        if (isFavorite) MemoryIcons.Favorite else MemoryIcons.FavoriteOutline, tr(if (isFavorite) S.unfavorite else S.favorite), "memory-favorite", offer,
        Modifier.graphicsLayer {
          scaleX = pop.value
          scaleY = pop.value
        },
      ) {
        if (busy) return@Action
        busy = true
        val on = !isFavorite
        scope.launch {
          val error = m.stage.actions.favorite(photo, on)
          busy = false
          if (error != null) {
            haptics.play(Haptic.Reject)
            return@launch say(refused)
          }
          photo.ref.remote?.let { m.favorites[it] = on }
          haptics.play(if (on) Haptic.ToggleOn else Haptic.ToggleOff)
          // It shows once the server has accepted it.
          if (!policy.reduced) pop.animateTo(1f, policy.movement(Spring.Bouncy), POP)
        }
      }
    }
    offers[MemoryAction.Share]?.let { offer ->
      Action(MemoryIcons.Share, tr(S.share), "memory-share", offer) {
        if (busy) return@Action
        busy = true
        // It goes on with the next photo only once the other app was opened, and that stops it by itself.
        m.paused = true
        scope.launch {
          if (!m.stage.actions.share(photo)) {
            haptics.play(Haptic.Reject)
            say(notShared)
          }
          busy = false
        }
      }
    }
    offers[MemoryAction.Timeline]?.let { offer ->
      Action(Icons.PhotosOutline, tr(S.view_in_timeline), "memory-timeline", offer) {
        haptics.play(Haptic.Tick)
        m.toTimeline {
          haptics.play(Haptic.Reject)
          say(nowhere)
        }
      }
    }
  }
}

@Composable
private fun Action(icon: ImageVector, label: String, tag: String, offer: Offer, modifier: Modifier = Modifier, onClick: () -> Unit) {
  Box(modifier.padding(start = 6.dp)) {
    val isOff = offer == Offer.Offline
    val offline = tr(S.offline)
    Box(Modifier.matchParentSize().graphicsLayer { alpha = if (isOff) .4f else 1f }.background(OnPhoto.content.copy(.16f), CircleShape))
    RoundButton(
      icon, label, tag, Modifier.semantics { if (isOff) stateDescription = offline }, tint = OnPhoto.content, enabled = !isOff, onClick = onClick,
    )
  }
}

@Composable
private fun OfflineMark() {
  Row(Modifier.padding(end = 6.dp).testTag("memory-offline"), verticalAlignment = Alignment.CenterVertically) {
    Icon(Icons.CloudOff, null, Modifier.size(16.dp), tint = OnPhoto.content.copy(.8f))
    Text(tr(S.offline), Modifier.padding(start = 5.dp), color = OnPhoto.content.copy(.8f), style = MaterialTheme.typography.labelLarge, maxLines = 1)
  }
}

/** After the last one. */
@Composable
internal fun Epilogue(play: MemoryPlay, pictures: MemoryPictures, here: Boolean, again: () -> Unit, close: () -> Unit) {
  val policy = LocalMotionPolicy.current
  val rise = remember { Animatable(0f) }
  LaunchedEffect(here) {
    if (!here) rise.snapTo(0f) else if (policy.reduced) policy.fading { rise.animateTo(1f, policy.fade()) } else rise.animateTo(1f, policy.movement(Spring.Gentle))
  }
  Box(Modifier.fillMaxSize().testTag("memory-epilogue").windowInsetsPadding(WindowInsets.safeDrawing)) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
      val low = maxHeight < 480.dp
      Column(
        Modifier.align(Alignment.Center).verticalScroll(rememberScrollState()).padding(horizontal = 28.dp).padding(top = 56.dp, bottom = 76.dp), horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        if (!low) Covers(play, pictures) { if (policy.reduced) 1f else rise.value }
        Icon(MemoryIcons.Done, null, Modifier.padding(top = 10.dp).size(40.dp), tint = OnPhoto.content)
        Text(tr(S.memories_all_caught_up), Modifier.padding(top = 14.dp).semantics { heading() }, color = OnPhoto.content, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        Text(tr(S.memories_check_back_tomorrow), Modifier.padding(top = 6.dp), color = OnPhoto.content.copy(.78f), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        MainButton(tr(S.memories_start_over), again, Modifier.padding(top = 22.dp).testTag("memory-again"), icon = MemoryIcons.Again, fill = false)
      }
      Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(0f to Color.Transparent, .4f to Night)).padding(top = 20.dp, bottom = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Up, null, Modifier.size(28.dp), tint = OnPhoto.content)
        Text(tr(S.memories_swipe_to_close), color = OnPhoto.content.copy(.85f), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
      }
      RoundButton(Icons.Back, tr(S.back), "memory-close", Modifier.padding(start = 6.dp, top = 15.dp), tint = OnPhoto.content, onClick = close)
    }
  }
}

/** The first three, spread like a hand of cards. */
@Composable
private fun Covers(play: MemoryPlay, pictures: MemoryPictures, spread: () -> Float) {
  val density = LocalDensity.current
  val side = with(density) { 112.dp.roundToPx() }
  Box(Modifier.size(260.dp, 190.dp), Alignment.Center) {
    for (k in listOf(0, 2, 1)) play.memories.getOrNull(k)?.let { memory ->
      val art = remember(memory) { MemoryArt(memory.cover.details, CardText(""), CardScale(density.density, density.density, false), pictures) }
      val policy = LocalMotionPolicy.current
      LaunchedEffect(art) { art.load(side, policy) }
      Canvas(
        Modifier.size(112.dp, 144.dp).graphicsLayer {
          val way = (k - 1) * spread()
          translationX = way * 66.dp.toPx()
          translationY = abs(way) * 10.dp.toPx()
          rotationZ = way * 9f
          shadowElevation = 10.dp.toPx()
          shape = RoundedCornerShape(CardRadius)
          clip = true
        },
      ) { drawIntoCanvas { art.draw(it.nativeCanvas, size.width, size.height, 0f, 1f, 0f) } }
    }
  }
}

private const val PARTS = 2
private const val POP = 9f
