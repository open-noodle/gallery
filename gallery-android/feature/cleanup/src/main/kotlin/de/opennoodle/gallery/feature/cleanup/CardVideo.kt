package de.opennoodle.gallery.feature.cleanup

import android.content.Context
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import de.opennoodle.gallery.core.rest.cleanup.CleanupPhoto
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min

/** One card's video. Main thread. */
interface CardClip {
  interface Listener {
    /** Its first picture is there. [ratio]: width by height, as it is shown. */
    fun onFrame(ratio: Float)

    /** At its end, by headphones pulled out, or for another app's sound too. */
    fun onPlaying(on: Boolean)
    fun onFailed()
  }

  fun start(into: TextureView, listener: Listener)

  /** From the start again once it has ended. */
  fun play()
  fun pause()
  fun release()
}

/** Something lies over the cards, such as a photo's details: a video does not go on behind it. */
internal val LocalCardsCovered = compositionLocalOf { false }

/** What a card's video is doing. */
@Stable
private class CardPlayer : CardClip.Listener {
  var clip by mutableStateOf<CardClip?>(null)
  var isLoading by mutableStateOf(false)
  var isPlaying by mutableStateOf(false)
  var failed by mutableStateOf(false)
  var ratio by mutableStateOf<Float?>(null)

  override fun onFrame(ratio: Float) {
    this.ratio = ratio
    isLoading = false
  }

  override fun onPlaying(on: Boolean) {
    isPlaying = on
  }

  override fun onFailed() {
    drop()
    failed = true
  }

  fun drop() {
    clip?.release()
    clip = null
    ratio = null
    isLoading = false
    isPlaying = false
  }
}

/**
 * A video on its card, as in the iOS app (`CardVideo.swift`): a play button in the middle plays it there, and the same button pauses it.
 * Nothing is fetched until it is asked for; it stops when the card goes or is [covered], or the app is left. [whole]: all of it is shown, else it fills the card.
 */
@Composable
internal fun CardVideo(
  photo: CleanupPhoto, pictures: CleanupPictures, whole: Boolean, modifier: Modifier = Modifier, covered: Boolean = LocalCardsCovered.current,
) = key(photo.id) {
  val player = remember { CardPlayer() }
  val scope = rememberCoroutineScope()
  DisposableEffect(player) { onDispose(player::drop) }
  LaunchedEffect(covered) { if (covered) player.clip?.pause() }
  LifecycleResumeEffect(player) { onPauseOrDispose { player.clip?.pause() } }
  fun toggle() {
    val clip = player.clip
    when {
      clip == null -> {
        player.failed = false
        player.isLoading = true
        scope.launch {
          val opened = pictures.video(photo)
          if (opened == null) player.onFailed() else player.clip = opened
        }
      }
      player.isPlaying -> clip.pause()
      else -> clip.play()
    }
  }
  Box(modifier.fillMaxSize(), Alignment.Center) {
    player.clip?.let { clip ->
      BoxWithConstraints(Modifier.fillMaxSize().clipToBounds(), Alignment.Center) {
        val (w, h) = constraints.maxWidth.toFloat() to constraints.maxHeight.toFloat()
        val ratio = player.ratio ?: (w / h)
        val wide = if (whole) min(w, h * ratio) else max(w, h * ratio)
        val density = LocalDensity.current
        AndroidView(
          { context ->
            TextureView(context).also {
              clip.start(it, player)
              if (!covered) clip.play()
            }
          },
          // The photo stays until there is a picture to put over it.
          Modifier.requiredSize(with(density) { wide.toDp() }, with(density) { (wide / ratio).toDp() }).alpha(if (player.ratio == null) 0f else 1f).testTag("card-clip"),
        )
      }
    }
    val label = tr(if (player.isPlaying) S.pause else S.play)
    Box(
      Modifier.size(64.dp).testTag("card-play").alpha(if (player.isPlaying && !player.isLoading) .55f else 1f).clip(CircleShape).background(OnPhoto.scrim)
        .clickable(enabled = !player.isLoading, role = Role.Button, onClick = ::toggle).semantics { contentDescription = label },
      Alignment.Center,
    ) {
      if (player.isLoading) CircularProgressIndicator(Modifier.size(32.dp), color = OnPhoto.content)
      else Icon(if (player.failed) CleanupIcons.Warning else if (player.isPlaying) CleanupIcons.Pause else CleanupIcons.Play, null, Modifier.size(36.dp), tint = OnPhoto.content)
    }
  }
}

/** [source] is played with its sound: it was asked for. */
@OptIn(UnstableApi::class)
class ExoCardClip(context: Context, private val source: MediaSource) : CardClip {
  private val player = ExoPlayer.Builder(context).setHandleAudioBecomingNoisy(true).build().apply {
    setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
  }
  private var events: Player.Listener? = null

  override fun start(into: TextureView, listener: CardClip.Listener) {
    events = object : Player.Listener {
      override fun onRenderedFirstFrame() = listener.onFrame(player.videoSize.ratio())

      override fun onEvents(player: Player, events: Player.Events) = listener.onPlaying(player.playWhenReady && player.playbackState != Player.STATE_ENDED)

      override fun onPlayerError(error: PlaybackException) = listener.onFailed()
    }.also(player::addListener)
    player.setVideoTextureView(into)
    player.setMediaSource(source)
    player.prepare()
  }

  private fun VideoSize.ratio() = if (width > 0 && height > 0) width * pixelWidthHeightRatio / height else 1f

  override fun play() {
    if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
    player.play()
  }

  override fun pause() = player.pause()

  override fun release() {
    events?.let(player::removeListener)
    events = null
    player.release()
  }
}
