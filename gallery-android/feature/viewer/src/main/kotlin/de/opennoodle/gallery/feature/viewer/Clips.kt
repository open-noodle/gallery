package de.opennoodle.gallery.feature.viewer

import android.content.Context
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import de.opennoodle.gallery.core.api.AssetDetails

/**
 * The moving pictures of a photo: a video, or the moving part of a motion photo. Where they are and with what credentials is the
 * app's (the session's client, as for memories).
 */
fun interface ClipSources {
  /** Null where there is nothing to play now: no file on the phone and no server. [original]: the uploaded file of a video. */
  fun open(photo: AssetDetails, original: Boolean): Clip?

  companion object {
    val None = ClipSources { _, _ -> null }
  }
}

/** One that plays. Main thread. */
interface Clip {
  interface Listener {
    /** There is a picture of it. */
    fun onFrame()

    fun onEnd()

    fun onFailed()

    /** Headphones were pulled out, or another app took the sound. */
    fun onInterrupted()
  }

  /** Into [into], a `SurfaceView` or a `TextureView`, from now on. Only the first time does it start from its beginning; a view made anew finds it where it is. */
  fun start(into: View, listener: Listener)

  /**
   * Its view and listener go, and it goes on as it is: nothing of a window that is made again stays with it. What happens
   * until the next [start] is told then: its end, or that it failed. Whether it still plays is [isPlaying].
   */
  fun detach()

  fun play(on: Boolean)
  val isPlaying: Boolean

  /** Over and over, except a motion photo. */
  fun loop(on: Boolean)

  /** Muted, it leaves other apps' sound alone. */
  fun mute(on: Boolean)

  /** Milliseconds; [duration] is 0 while unknown. */
  val position: Long
  val duration: Long
  fun seek(to: Long)

  fun release()
}

/** [source] knows where a photo's clip is, if anywhere. */
@OptIn(UnstableApi::class)
class ExoClips(private val context: Context, private val source: (AssetDetails, Boolean) -> MediaSource?) : ClipSources {
  override fun open(photo: AssetDetails, original: Boolean): Clip? = source(photo, original)?.let { ExoClip(context, it) }
}

@OptIn(UnstableApi::class)
private class ExoClip(context: Context, private val source: MediaSource) : Clip {
  private val player = ExoPlayer.Builder(context).setHandleAudioBecomingNoisy(true).build()
  private var listener: Clip.Listener? = null
  private var muted = false
  private var isPrepared = false
  private var isDetached = false

  private val events = object : Player.Listener {
    override fun onRenderedFirstFrame() {
      listener?.onFrame()
    }

    override fun onPlaybackStateChanged(state: Int) {
      if (state == Player.STATE_ENDED) listener?.onEnd()
    }

    override fun onPlayerError(error: PlaybackException) {
      listener?.onFailed()
    }

    override fun onPlayWhenReadyChanged(on: Boolean, reason: Int) {
      val lost = reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY || reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS
      if (!on && lost) listener?.onInterrupted()
    }
  }

  init {
    focus()
  }

  override fun start(into: View, listener: Clip.Listener) {
    this.listener = listener
    when (into) {
      is SurfaceView -> player.setVideoSurfaceView(into)
      is TextureView -> player.setVideoTextureView(into)
      else -> throw IllegalArgumentException("a video cannot play into $into")
    }
    if (!isPrepared) {
      isPrepared = true
      player.addListener(events)
      player.setMediaSource(source)
      player.prepare()
    } else if (isDetached) {
      // Nobody heard it.
      if (player.playerError != null) listener.onFailed() else if (player.playbackState == Player.STATE_ENDED) listener.onEnd()
    }
    isDetached = false
  }

  override fun detach() {
    listener = null
    isDetached = true
    player.clearVideoSurface()
  }

  override fun play(on: Boolean) {
    if (on && player.playbackState == Player.STATE_ENDED) player.seekTo(0)
    // Told again, the player would ask for the sound again, and take it from a call that has it for a while.
    if (player.playWhenReady != on) player.playWhenReady = on
  }

  override val isPlaying get() = player.playWhenReady && player.playbackState != Player.STATE_ENDED

  override fun loop(on: Boolean) {
    player.repeatMode = if (on) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
  }

  override fun mute(on: Boolean) {
    // The same again, it would ask for the sound again too.
    if (on == muted) return
    muted = on
    focus()
  }

  /** Sound takes the system's audio focus and gives it back; a muted clip leaves it alone. */
  private fun focus() {
    player.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), !muted)
    player.volume = if (muted) 0f else 1f
  }

  override val position get() = player.currentPosition.coerceAtLeast(0)
  override val duration get() = player.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0

  override fun seek(to: Long) = player.seekTo(to.coerceAtLeast(0))

  override fun release() {
    listener = null
    player.removeListener(events)
    player.release()
  }
}
