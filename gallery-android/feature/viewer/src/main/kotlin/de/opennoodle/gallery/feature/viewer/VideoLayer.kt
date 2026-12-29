package de.opennoodle.gallery.feature.viewer

import android.content.Context
import android.graphics.RectF
import android.os.Build
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.ViewerSettings
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlin.math.roundToInt

/** The clip of the open photo, for its controls. Main thread. */
@Stable
internal class Player {
  var clip by mutableStateOf<Clip?>(null)
  var playing by mutableStateOf(false)
  var position by mutableLongStateOf(0L)
  var duration by mutableLongStateOf(0L)
  var muted by mutableStateOf(false)
  var ended by mutableStateOf(false)

  /** Seeking or details hold it; letting go plays on if it played. */
  var held by mutableStateOf(false)

  /** It was told to play or not on its first frame: what is asked of it now stays. */
  var isStarted by mutableStateOf(false)

  /** It is not to be taken to the moment it was opened for any more ([MomentsState.hasArrived]). */
  var hasArrived = false

  val hasClip get() = clip != null

  fun toggle() {
    val now = clip ?: return
    val on = !playing
    now.play(on)
    playing = on
    ended = false
  }

  fun seek(to: Long) {
    clip?.seek(to)
    position = to
  }

  fun mute(on: Boolean) {
    muted = on
    clip?.mute(on)
  }
}

/** What is known of the open photo's picture: whether the size asked for came, or another stands in. */
@Stable
internal class PictureNote {
  var isExact by mutableStateOf(true)

  /** The photo at rest, for the window's brightness; null while none is. */
  var settled by mutableStateOf<SettledPicture?>(null)
}

/**
 * The open video, or the motion of a motion photo while it is held: its poster does the flying, and the clip fades in over it at
 * rest. It plays when it is the settled page and the viewer rests, on its own if autoplay is on; it pauses when the
 * app is left, and plays on when it comes back only if it played (not Flutter's `video_viewer.widget.dart:60`). Above its details it
 * stays on the frame it stopped on: its poster there would be a leap back to its first.
 */
@Composable
internal fun VideoLayer(
  stage: ViewerStage,
  m: ViewerMotion,
  photo: AssetDetails,
  isSettled: Boolean,
  settings: ViewerSettings,
  online: Boolean,
  motionPlaying: Boolean,
  fit: RectF,
  /** Where the photo is drawn now: [fit], zoomed, moved, and pushed by its details. Read where it is drawn. */
  place: (RectF) -> RectF,
  player: Player,
  faceBox: FaceBox? = null,
) {
  val isFilm = photo.isVideo()
  // A television plays it instead (`video_viewer.widget.dart`: no player while casting).
  val cast by stage.casting.state.collectAsStateWithLifecycle()
  val wanted = isSettled && m.landed && !m.isClosing && (isFilm || motionPlaying) && !(isFilm && cast.isConnected && photo.ref.remote != null)
  if (!wanted) return
  // The network coming and going leaves a clip that plays alone; one that could not be had is tried again when it comes.
  var attempt by remember(photo.ref, settings.originalVideo) { mutableIntStateOf(0) }
  val original = settings.originalVideo && isFilm
  // The clip the window before left for this one, which goes on where it is (#1480); else a new one.
  val given = remember(photo.ref, settings.originalVideo, attempt) { stage.kept?.take(photo.ref, original) }
  val clip = remember(photo.ref, settings.originalVideo, attempt) { given?.clip ?: stage.clips.open(photo, original) }
  var failed by remember(clip) { mutableStateOf(false) }
  val isOnline by rememberUpdatedState(online)
  LaunchedEffect(clip, failed) {
    if (clip != null && !failed) return@LaunchedEffect
    snapshotFlow { isOnline }.drop(1).first { it }
    attempt++
  }
  if (clip == null) return
  var frame by remember(clip) { mutableStateOf(false) }
  val view = remember(clip) { mutableStateOf<View?>(null) }
  val policy = LocalMotionPolicy.current
  val seen = remember(clip) { Animatable(0f) }
  // It played when the app was left.
  var resume by remember(clip) { mutableStateOf(false) }
  val face by rememberUpdatedState(faceBox)
  DisposableEffect(clip) {
    player.clip = clip
    player.ended = false
    if (given != null) {
      player.muted = given.muted
      // Not first at 0: the box over a face goes where the video has left its moment.
      player.position = clip.position
      player.duration = clip.duration
      player.playing = clip.isPlaying || given.waits
      player.isStarted = true
    }
    onDispose {
      val waits = (player.playing || resume) && !clip.isPlaying
      if (player.clip === clip) {
        player.clip = null
        player.playing = false
        player.isStarted = false
      }
      val kept = stage.kept
      if (kept != null && stage.isMadeAgain() && isFilm && !failed) {
        kept.put(
          KeptClip.Kept(clip, photo.ref, original, player.muted, waits).also {
            it.face = face
            it.hasArrived = player.hasArrived
          },
        )
      } else {
        clip.release()
      }
    }
  }
  fun isHeld() = m.info.value > 0f || player.held
  LaunchedEffect(clip) {
    // Once for each view, as soon as it is there.
    snapshotFlow { view.value }.filterNotNull().collect { into ->
      clip.loop(isFilm && settings.loop)
      clip.mute(player.muted)
      clip.start(into, object : Clip.Listener {
        override fun onFrame() {
          frame = true
        }

        override fun onEnd() {
          // A finger that passes the end may come back from it, and lets it play on.
          if (!isHeld()) player.playing = false
          player.ended = true
        }

        override fun onFailed() {
          player.playing = false
          failed = true
        }

        override fun onInterrupted() {
          player.playing = false
        }
      })
      // A view made again (the layer was laid out anew, or its window was) goes on as it was: playing, or paused where a moment put it.
      val start = if (player.isStarted) player.playing else !isFilm || settings.autoplay
      clip.play(start && !isHeld())
      player.playing = start
      player.isStarted = true
    }
  }
  // Details hold it, and give it back.
  LaunchedEffect(clip) {
    var before = false
    snapshotFlow(::isHeld).collect { hold ->
      if (hold) {
        clip.play(false)
      } else if (before && player.playing) {
        clip.play(true)
        player.ended = false
      }
      before = hold
    }
  }
  LaunchedEffect(clip) {
    while (true) {
      player.position = clip.position
      player.duration = clip.duration
      delay(POSITION_MS)
    }
  }
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  DisposableEffect(clip, lifecycle) {
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        // Made again, the window is there at once: it plays on.
        Lifecycle.Event.ON_STOP -> if (!stage.isMadeAgain()) {
          resume = player.playing
          clip.play(false)
          player.playing = false
        }
        // The locked folder closed while the app was away: its video is here until the next frame, and plays no more.
        Lifecycle.Event.ON_START -> if (resume && stage.opened?.let { stage.mayOpen(it.scope) } == true) {
          // Held, it plays on when it is let go.
          if (m.info.value <= 0f && !player.held) clip.play(true)
          player.playing = true
          resume = false
        }
        else -> Unit
      }
    }
    lifecycle.addObserver(observer)
    onDispose { lifecycle.removeObserver(observer) }
  }
  // The screen stays on while it plays.
  val host = LocalView.current
  DisposableEffect(player.playing) {
    host.keepScreenOn = player.playing
    onDispose { host.keepScreenOn = false }
  }
  val shown = frame && m.drag.value == Offset.Zero
  // One that went on over a turn is there on its first frame; from then on it comes and goes like the others.
  var isAtOnce by remember(clip) { mutableStateOf(given != null) }
  LaunchedEffect(shown) {
    if (shown && isAtOnce) {
      isAtOnce = false
      seen.snapTo(1f)
    } else {
      policy.fading { seen.animateTo(if (shown) 1f else 0f, policy.fade(Duration.Quick)) }
    }
  }
  val density = LocalDensity.current
  val now = remember { RectF() }
  // Moved and scaled as its picture is, and laid out only once: a view of another size would show its frame at the old one first.
  fun GraphicsLayerScope.follow() {
    place(now)
    transformOrigin = TransformOrigin(0f, 0f)
    scaleX = now.width() / fit.width()
    scaleY = now.height() / fit.height()
    translationX = now.left - fit.left
    translationY = now.top - fit.top
  }
  Box(Modifier.offset { IntOffset(fit.left.roundToInt(), fit.top.roundToInt()) }) {
    AndroidView(
      { videoView(it).also { made -> view.value = made } },
      Modifier.requiredSize(with(density) { fit.width().toDp() }, with(density) { fit.height().toDp() }).graphicsLayer { follow() }.testTag("viewer-clip"),
      // Its own alpha: a SurfaceView lies behind the window and is seen through a hole in it. A layer's alpha leaves that hole wide open.
      update = { it.alpha = if (m.drag.value != Offset.Zero) 0f else seen.value },
    )
  }
  // Beside the video, not in its box: a box coming or going must leave the video's view as it is.
  Box(Modifier.offset { IntOffset(fit.left.roundToInt(), fit.top.roundToInt()) }) {
    FaceBoxLayer(faceBox, Modifier.requiredSize(with(density) { fit.width().toDp() }, with(density) { fit.height().toDp() }).graphicsLayer { follow() })
  }
}

/**
 * What a video is drawn into. A SurfaceView shows HDR, and a TextureView makes it SDR (#1475). Below Android 14 a SurfaceView cannot fade over
 * what lies under it, so the TextureView stays there.
 */
internal fun videoView(context: Context): View =
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
    // Its surface stays while the app is away, so that coming back shows no gap.
    SurfaceView(context).apply { setSurfaceLifecycle(SurfaceView.SURFACE_LIFECYCLE_FOLLOWS_ATTACHMENT) }
  } else {
    TextureView(context)
  }

/** Play or pause, where it is, a bar to seek on, and the sound (`video_controls.dart`). */
@Composable
internal fun VideoControls(player: Player) {
  Row(Modifier.widthIn(max = 620.dp).fillMaxWidth().padding(horizontal = 14.dp).testTag("viewer-video"), verticalAlignment = Alignment.CenterVertically) {
    val icon = when {
      player.ended -> ViewerIcons.Replay
      player.playing -> ViewerIcons.Pause
      else -> ViewerIcons.Play
    }
    RoundButton(icon, tr(if (player.playing) S.pause else S.play), "viewer-play", tint = OnPhoto.content) { player.toggle() }
    Text(time(player.position), color = OnPhoto.content, style = MaterialTheme.typography.bodySmall)
    val length = player.duration.coerceAtLeast(1)
    var seeking by remember { mutableStateOf(false) }
    fun seek(x: Float, width: Int) = player.seek((length * (x / width).coerceIn(0f, 1f)).toLong())
    Canvas(
      Modifier.weight(1f).padding(horizontal = 12.dp).height(40.dp).testTag("viewer-seek")
        .semantics {
          progressBarRangeInfo = ProgressBarRangeInfo(player.position.toFloat(), 0f..length.toFloat())
          setProgress { player.seek(it.toLong()); true }
        }
        .pointerInput(player) { detectTapGestures { seek(it.x, size.width) } }
        .pointerInput(player) {
          detectHorizontalDragGestures(
            onDragStart = {
              seeking = true
              player.held = true
            },
            onDragEnd = {
              seeking = false
              player.held = false
            },
            onDragCancel = {
              seeking = false
              player.held = false
            },
          ) { change, _ ->
            change.consume()
            seek(change.position.x, size.width)
          }
        },
    ) {
      val y = size.height / 2
      val x = size.width * (player.position / length.toFloat()).coerceIn(0f, 1f)
      val thick = 4.dp.toPx()
      drawLine(Color.White.copy(.3f), Offset(0f, y), Offset(size.width, y), thick, StrokeCap.Round)
      drawLine(Color.White, Offset(0f, y), Offset(x, y), thick, StrokeCap.Round)
      drawCircle(Color.White, if (seeking) 9.dp.toPx() else 7.dp.toPx(), Offset(x, y))
    }
    Text(time(player.duration), color = OnPhoto.content.copy(.8f), style = MaterialTheme.typography.bodySmall)
    RoundButton(if (player.muted) ViewerIcons.Muted else ViewerIcons.Sound, tr(if (player.muted) S.media_chrome_unmute else S.media_chrome_mute), "viewer-sound", tint = OnPhoto.content) {
      player.mute(!player.muted)
    }
  }
}

private fun time(ms: Long): String {
  val seconds = ms / 1000
  return if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60) else "%d:%02d".format(seconds / 60, seconds % 60)
}

private const val POSITION_MS = 200L
