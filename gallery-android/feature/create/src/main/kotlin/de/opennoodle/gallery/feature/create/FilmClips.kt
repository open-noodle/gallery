package de.opennoodle.gallery.feature.create

import android.content.Context
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.runtime.mutableStateMapOf
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.create.CreatePhoto
import de.opennoodle.gallery.core.model.create.Film
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** One video of a film: its [index] there, the [part] of it that is shown, and when it is first seen, in seconds of the film. */
data class FilmClip(val photo: CreatePhoto, val index: Int, val part: Film.Clip, val due: Double) {
  val id: RemoteId get() = photo.id
}

/** What plays one video in the preview. Main thread. */
interface FilmPlayer {
  /** It has a picture to show, stands where it was told to, or cannot be played. */
  var onChange: () -> Unit

  /** Headphones were pulled out. */
  var onInterrupted: () -> Unit
  val isReady: Boolean
  val hasFailed: Boolean

  /** It looks for a place or waits for more of the video: a jump now would only take longer. */
  val isBusy: Boolean
  val isPlaying: Boolean

  /** Seconds. */
  val position: Double

  /** Null until it is known. */
  val duration: Double?
  fun showIn(view: TextureView)
  fun jump(seconds: Double)
  fun play(on: Boolean)
  fun loudness(share: Double)
  fun release()
}

/** The sound belongs to the preview, whose music has the say over other apps' sound. */
@OptIn(UnstableApi::class)
class ExoFilmPlayer(context: Context, source: MediaSource) : FilmPlayer {
  override var onChange: () -> Unit = {}
  override var onInterrupted: () -> Unit = {}
  override var isReady = false
    private set
  override var hasFailed = false
    private set
  private val player = ExoPlayer.Builder(context).setHandleAudioBecomingNoisy(true).build().apply {
    volume = 0f
    addListener(object : Player.Listener {
      override fun onRenderedFirstFrame() {
        isReady = true
        onChange()
      }

      override fun onPlaybackStateChanged(state: Int) = onChange()

      override fun onPlayerError(error: PlaybackException) {
        hasFailed = true
        onChange()
      }

      override fun onPlayWhenReadyChanged(on: Boolean, reason: Int) {
        if (!on && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) onInterrupted()
      }
    })
    setMediaSource(source)
    prepare()
  }

  override val isBusy: Boolean get() = player.playbackState == Player.STATE_BUFFERING || player.playbackState == Player.STATE_IDLE
  override val isPlaying: Boolean get() = player.playWhenReady
  override val position: Double get() = player.currentPosition / 1000.0
  override val duration: Double? get() = player.duration.takeIf { it != C.TIME_UNSET }?.let { it / 1000.0 }

  override fun showIn(view: TextureView) = player.setVideoTextureView(view)

  override fun jump(seconds: Double) = player.seekTo((seconds * 1000).toLong())

  override fun play(on: Boolean) {
    player.playWhenReady = on
  }

  override fun loudness(share: Double) {
    if (player.volume != share.toFloat()) player.volume = share.toFloat()
  }

  override fun release() = player.release()
}

/**
 * Plays the videos of a film in its preview, in step with the film, as the web's `film-clips.svelte.ts` and the iPhone app's `FilmClips` do. A
 * phone plays only a few at once, so there are the ones that are seen and the next: three at most. [open] is null for what cannot be
 * played now, [changed] when one is to be put where the film is, [interrupted] when nothing is to be heard any more.
 */
class FilmClips(private val open: (CreatePhoto) -> FilmPlayer?, private val changed: () -> Unit, private val interrupted: () -> Unit) {
  private class Place {
    /** Where it was told to stand still. Not again: it may never be there to the hair. */
    var at: Double? = null
  }

  val players = mutableStateMapOf<RemoteId, FilmPlayer>()

  /** Those that have a picture to show. Of the others the still picture stays. */
  val ready = mutableStateMapOf<RemoteId, Boolean>()
  private val places = HashMap<RemoteId, Place>()

  /** Makes the videos show what the film shows at [time], and loads the one that is due next. */
  fun follow(clips: List<FilmClip>, shots: List<Film.Shot>, time: Double, isPlaying: Boolean, isHeard: Boolean) {
    val next = clips.filter { it.due > time && it.due < time + AHEAD }.minByOrNull { it.due }
    val needed = clips.filter { clip -> clip == next || shots.any { it.index == clip.index } }
    for (id in places.keys - needed.map { it.id }.toSet()) letGo(id)
    for (clip in needed) {
      val shot = shots.firstOrNull { it.index == clip.index }
      if (clip.id !in places) {
        if (shot != null || isPlaying) load(clip.photo)
      }
      val player = players[clip.id] ?: continue
      if (shot != null) show(clip.id, player, clip.part.start + shot.at, isPlaying, if (isHeard) loudness(shot, shots) else 0.0)
      // It waits where it will begin.
      else show(clip.id, player, clip.part.start, isPlaying = false, loudness = 0.0)
    }
  }

  /** The sound fades with the picture. */
  private fun loudness(shot: Film.Shot, shots: List<Film.Shot>) = shots.last().let { above -> if (above == shot) shot.opacity else 1 - above.opacity }

  private fun show(id: RemoteId, player: FilmPlayer, wanted: Double, isPlaying: Boolean, loudness: Double) {
    val place = places.getValue(id)
    player.loudness(loudness)
    // At its end it stands still.
    val end = player.duration ?: Double.MAX_VALUE
    val at = min(wanted, max(0.0, end - .05))
    val plays = isPlaying && wanted < end
    val off = abs(player.position - at)
    if (!player.isBusy && if (plays) off > TOLERANCE else off > .02 && place.at != at) {
      place.at = at
      player.jump(at)
    }
    if (plays) place.at = null
    if (player.isPlaying != plays) player.play(plays)
  }

  private fun load(photo: CreatePhoto) {
    val id = photo.id
    places[id] = Place()
    val player = open(photo) ?: return
    players[id] = player
    player.onInterrupted = interrupted
    player.onChange = {
      if (players[id] === player) {
        if (player.isReady && !player.hasFailed) ready[id] = true else ready.remove(id)
        changed()
      }
    }
    if (player.isReady) ready[id] = true
  }

  private fun letGo(id: RemoteId) {
    places.remove(id)
    ready.remove(id)
    players.remove(id)?.release()
  }

  fun pause() {
    for (player in players.values) if (player.isPlaying) player.play(false)
  }

  fun close() {
    for (id in places.keys.toList()) letGo(id)
  }

  private companion object {
    /** Seconds a video may run ahead of the film or behind it. Every correction is a small jump. */
    const val TOLERANCE = .3

    /** How long before it is seen a video is loaded. */
    const val AHEAD = 5.0
  }
}
