package de.opennoodle.gallery.feature.memories

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

@Composable
internal fun Chrome(m: PlayerState, reel: Reel, words: MemoryWords, here: Boolean, muted: Boolean, online: Boolean, onMute: () -> Unit) {
  val shot = reel.shot
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  var message by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(message) {
    if (message == null) return@LaunchedEffect
    delay(MESSAGE_MS)
    message = null
  }
  // In a few frames, while it is not yet seen: all of it at once is a frame that is missed.
  var parts by remember { mutableIntStateOf(0) }
  LaunchedEffect(Unit) {
    while (parts < PARTS) {
      withFrameNanos { }
      parts++
    }
  }
  Box(Modifier.fillMaxSize()) {
    Box(Modifier.fillMaxWidth().height(170.dp).background(Brush.verticalGradient(listOf(Color.Black.copy(.6f), Color.Transparent))))
    Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(top = 8.dp)) {
      Canvas(Modifier.padding(horizontal = 14.dp).fillMaxWidth().height(3.dp).testTag("memory-progress")) { progress(reel, rtl) }
      Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        RoundButton(Icons.Close, tr(S.close), "memory-close") { m.close() }
        Spacer(Modifier.weight(1f))
        if (!online) OfflineMark()
        if (shot.isFilm && !shot.noClip) RoundButton(if (muted) MemoryIcons.Muted else MemoryIcons.Sound, tr(if (muted) S.media_chrome_unmute else S.media_chrome_mute), "memory-sound", onClick = onMute)
        RoundButton(if (m.paused) MemoryIcons.Play else MemoryIcons.Pause, tr(if (m.paused) S.play_memories else S.pause_memories), "memory-pause") { m.paused = !m.paused }
      }
    }
    if (parts >= 1) Foot(m, reel, words, here, online, message, parts >= PARTS, Modifier.align(Alignment.BottomCenter)) { message = it }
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
private fun Foot(m: PlayerState, reel: Reel, words: MemoryWords, here: Boolean, online: Boolean, message: String?, isWhole: Boolean, modifier: Modifier, say: (String) -> Unit) {
  val shot = reel.shot
  val policy = LocalMotionPolicy.current
  Column(
    modifier.fillMaxWidth().background(Brush.verticalGradient(0f to Color.Transparent, .5f to Color.Black.copy(.42f), 1f to Color.Black.copy(.72f)))
      .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)).padding(start = 20.dp, end = 8.dp, top = 70.dp, bottom = 14.dp),
  ) {
    if (message != null) Text(
      message, Modifier.padding(bottom = 10.dp).clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(.7f)).padding(horizontal = 14.dp, vertical = 8.dp)
        .semantics { liveRegion = LiveRegionMode.Polite }.testTag("memory-message"),
      color = Color.White, fontSize = 15.sp,
    )
    FlowRow(Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.Bottom) {
      Column(Modifier.weight(1f).padding(end = 8.dp, bottom = 6.dp).heightIn(min = 48.dp)) {
        Text(
          words.title(reel.memory, shot.details), Modifier.semantics { heading() }, color = Color.White, fontSize = 28.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold,
          letterSpacing = (-.5).sp, maxLines = 3, overflow = TextOverflow.Ellipsis,
        )
        AnimatedContent(
          shot, Modifier.padding(top = 3.dp), { fadeIn(policy.fade(Duration.Base)) togetherWith fadeOut(policy.fade(Duration.Base)) using null }, label = "line",
        ) { one ->
          val note = if (one.isFilm && one.noClip) "\n" + tr(S.memories_video_needs_server) else ""
          Text(
            listOfNotNull(words.date(one.details), one.photo.city).joinToString(" · ") + note,
            color = Color.White.copy(.86f), fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 3, overflow = TextOverflow.Ellipsis,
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
        if (isFavorite) Color(0xFFFF5470) else Color.White,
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
private fun Action(icon: ImageVector, label: String, tag: String, offer: Offer, modifier: Modifier = Modifier, tint: Color = Color.White, onClick: () -> Unit) {
  Box(modifier.padding(start = 6.dp)) {
    val isOff = offer == Offer.Offline
    Box(Modifier.matchParentSize().graphicsLayer { alpha = if (isOff) .4f else 1f }.background(Color.White.copy(.16f), CircleShape))
    RoundButton(icon, label, tag, tint = tint, isOff = isOff, onClick = onClick)
  }
}

@Composable
internal fun RoundButton(icon: ImageVector, label: String, tag: String, modifier: Modifier = Modifier, tint: Color = Color.White, isOff: Boolean = false, onClick: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  val offline = tr(S.offline)
  Box(
    modifier.size(48.dp).clip(CircleShape).testTag(tag).clickable(source, null, enabled = !isOff, role = Role.Button, onClick = onClick)
      .semantics {
        contentDescription = label
        if (isOff) {
          stateDescription = offline
          disabled()
        }
      }
      .focusRing(source, CircleShape).pressed(source, Press.Control),
    Alignment.Center,
  ) { Icon(icon, null, Modifier.graphicsLayer { alpha = if (isOff) .4f else 1f }, tint = tint) }
}

@Composable
private fun OfflineMark() {
  Row(Modifier.padding(end = 6.dp).testTag("memory-offline"), verticalAlignment = Alignment.CenterVertically) {
    Icon(Icons.CloudOff, null, Modifier.size(16.dp), tint = Color.White.copy(.8f))
    Text(tr(S.offline), Modifier.padding(start = 5.dp), color = Color.White.copy(.8f), fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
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
        Icon(MemoryIcons.Done, null, Modifier.padding(top = 10.dp).size(40.dp), tint = Color(0xFFAFC6FF))
        Text(tr(S.memories_all_caught_up), Modifier.padding(top = 14.dp).semantics { heading() }, color = Color.White, fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Text(tr(S.memories_check_back_tomorrow), Modifier.padding(top = 6.dp), color = Color.White.copy(.78f), fontSize = 16.sp, textAlign = TextAlign.Center)
        Button(again, Modifier.padding(top = 22.dp).heightIn(min = 52.dp).testTag("memory-again"), colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Night)) {
          Icon(MemoryIcons.Again, null, Modifier.size(20.dp))
          Text(tr(S.memories_start_over), Modifier.padding(start = 8.dp), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
      }
      Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(0f to Color.Transparent, .4f to Night)).padding(top = 20.dp, bottom = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(MemoryIcons.Up, null, Modifier.size(28.dp), tint = Color.White)
        Text(tr(S.memories_swipe_to_close), color = Color.White.copy(.85f), fontSize = 14.sp, textAlign = TextAlign.Center)
      }
      RoundButton(Icons.Close, tr(S.close), "memory-close", modifier = Modifier.padding(start = 6.dp, top = 15.dp), onClick = close)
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
          shape = RoundedCornerShape(26.dp)
          clip = true
        },
      ) { drawIntoCanvas { art.draw(it.nativeCanvas, size.width, size.height, 0f, 1f, 0f) } }
    }
  }
}

private const val PARTS = 2
private const val MESSAGE_MS = 4_000L
private const val POP = 9f
