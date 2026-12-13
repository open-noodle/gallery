package de.opennoodle.gallery.feature.memories

import android.content.Context
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import de.opennoodle.gallery.core.api.AssetDetails

/** Moving pictures of a memory: a video, or the moving part of a photo. */
interface ClipSources {
  /** Null where there is nothing to play now: the photo is a picture then. */
  fun open(photo: AssetDetails): Clip?

  object None : ClipSources {
    override fun open(photo: AssetDetails): Clip? = null
  }
}

/** One that plays. Main thread. */
interface Clip {
  interface Listener {
    /** There is a picture of it. */
    fun onFrame()
    fun onEnd()
    fun onFailed()

    /** Headphones were pulled out, or another app sounds. */
    fun onInterrupted()
  }

  fun start(into: TextureView, listener: Listener)
  fun play(on: Boolean)

  /** Muted, it leaves other apps' sound alone. */
  fun mute(on: Boolean)

  /** From 0 to 1; null while its length is not known. */
  val progress: Float?

  fun release()
}

/** [source] knows where the photo's clip is, if anywhere. */
@OptIn(UnstableApi::class)
class ExoClips(private val context: Context, private val source: (AssetDetails) -> MediaSource?) : ClipSources {
  override fun open(photo: AssetDetails): Clip? = source(photo)?.let { ExoClip(context, it) }
}

@OptIn(UnstableApi::class)
private class ExoClip(context: Context, private val source: MediaSource) : Clip {
  private val player = ExoPlayer.Builder(context).setHandleAudioBecomingNoisy(true).build().apply {
    repeatMode = Player.REPEAT_MODE_OFF
    volume = 0f
  }
  private var listener: Clip.Listener? = null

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
      if (!on && (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY || reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)) listener?.onInterrupted()
    }
  }

  override fun start(into: TextureView, listener: Clip.Listener) {
    this.listener = listener
    player.addListener(events)
    player.setVideoTextureView(into)
    player.setMediaSource(source)
    player.prepare()
  }

  override fun play(on: Boolean) {
    player.playWhenReady = on
  }

  override fun mute(on: Boolean) {
    player.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), !on)
    player.volume = if (on) 0f else 1f
  }

  override val progress: Float?
    get() = player.duration.takeIf { it > 0 }?.let { (player.currentPosition / it.toFloat()).coerceIn(0f, 1f) }

  override fun release() {
    listener = null
    player.removeListener(events)
    player.release()
  }
}
