package de.opennoodle.gallery.feature.memories

import android.view.TextureView
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView
import de.opennoodle.gallery.ui.motion.Duration
import kotlin.math.abs
import kotlin.math.max

/** A film plays to its end, a motion photo once, and rests. The still underneath does the flying. */
@Composable
internal fun ClipView(m: PlayerState, shot: Shot, muted: Boolean, online: Boolean, onEnd: () -> Unit) {
  val clip = remember(shot) { m.stage.clips.open(shot.details) }
  // What cannot be played is a picture like the others.
  LaunchedEffect(shot, clip) { shot.noClip = clip == null }
  if (clip == null) return
  var frame by remember(shot) { mutableStateOf(false) }
  var done by remember(shot) { mutableStateOf(false) }
  var started by remember(shot) { mutableStateOf(false) }
  val end by rememberUpdatedState(onEnd)
  val view = remember(shot) { mutableStateOf<TextureView?>(null) }
  DisposableEffect(clip) {
    m.clipBusy = true
    onDispose {
      m.clipBusy = false
      clip.release()
    }
  }
  val landed = m.landed
  LaunchedEffect(clip, landed, view.value) {
    val into = view.value
    if (!landed || started || into == null) return@LaunchedEffect
    started = true
    clip.start(into, object : Clip.Listener {
      override fun onFrame() {
        frame = true
      }

      override fun onEnd() {
        done = true
        m.clipBusy = false
        if (shot.isFilm) end()
      }

      override fun onFailed() {
        done = true
        m.clipBusy = false
        shot.noClip = true
      }

      override fun onInterrupted() {
        m.paused = true
      }
    })
  }
  LaunchedEffect(clip, started) { if (started) snapshotFlow { m.running }.collect { clip.play(it) } }
  // A motion photo is silent: it is a photo.
  LaunchedEffect(clip, muted) { clip.mute(muted || !shot.isFilm) }
  if (shot.isFilm) LaunchedEffect(clip) {
    while (true) {
      withFrameNanos { }
      if (!done) clip.progress?.let { shot.t = it }
    }
  }
  val seen = remember(shot) { Animatable(0f) }
  val isSeen = frame && !done && landed
  LaunchedEffect(isSeen) { m.policy.fading { seen.animateTo(if (isSeen) 1f else 0f, m.policy.fade(Duration.Base)) } }
  BoxWithConstraints(Modifier.fillMaxSize(), Alignment.Center) {
    val w = constraints.maxWidth.toFloat()
    val h = constraints.maxHeight.toFloat()
    val ratio = shot.best?.let(shot::shape) ?: shot.ratio.takeIf { it > 0f } ?: (w / h)
    val pw = restWidth(ratio, w, h, shot.isFilm)
    val density = LocalDensity.current
    AndroidView(
      { TextureView(it).also { made -> view.value = made } },
      Modifier.requiredSize(with(density) { pw.toDp() }, with(density) { (pw / ratio).toDp() }).testTag("memory-clip").graphicsLayer {
        val pull = (max(0f, m.drag.value.y) / (h * .5f)).coerceIn(0f, 1f)
        val z = (1f - .34f * pull) * (1 - .1f * m.back.value)
        scaleX = z
        scaleY = z
        val slide = m.slide.value
        translationX = m.drag.value.x + m.shift(0, slide.x * m.direction / w) * w * m.direction
        translationY = m.drag.value.y + m.shift(0, slide.y / h) * h
        alpha = if (m.open < .995f || slide.x * m.direction > 0f || slide.y > 0f) 0f
        else seen.value * m.fade.value * (1 - .5f * (abs(slide.x) / w + abs(slide.y) / h).coerceIn(0f, 1f))
      },
    )
  }
}
