package de.opennoodle.gallery.feature.memories

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.annotation.OptIn
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToLong

/** One of the loops under a recap, [samples] long at 44.1 kHz. */
data class RecapTrack(val id: String, val bpm: Int, val samples: Int) {
  /** How long a page stays that begins [position] ms into the loop, so that it ends on every other beat and near [wanted]. */
  fun fitting(position: Double, wanted: Double): Double {
    // Not 60 / bpm: a loop is a whole number of samples, so its beats are a hair off.
    val step = samples * 1000.0 / RATE / 16
    return ((position + wanted) / step).roundToLong() * step - position
  }

  companion object {
    const val RATE = 44_100

    fun all(context: Context): List<RecapTrack> {
      val list = JSONArray(context.assets.open("$FOLDER/tracks.json").use { it.readBytes().decodeToString() })
      return List(list.length()) { list.getJSONObject(it).run { RecapTrack(getString("id"), getInt("bpm"), getInt("samples")) } }
    }

    internal const val FOLDER = "recap-music"
  }
}

/** The music under a recap: off until someone turns it on, then what they chose last on this phone. Main thread. */
interface RecapMusic {
  /** Without any there is no music to choose. */
  val tracks: List<RecapTrack>
  val chosen: RecapTrack?
  fun choose(track: RecapTrack?)

  /** Reads what there is and was chosen, and plays that. It returns once [chosen] plays, and is called again after every choice. */
  suspend fun play()
  fun pause(on: Boolean)

  /** How long the page that begins now stays: [wanted] ms, or a little more or less so that it turns on the beat. */
  fun stay(wanted: Float): Float
  fun close()

  object None : RecapMusic {
    override val tracks = emptyList<RecapTrack>()
    override val chosen: RecapTrack? = null
    override fun choose(track: RecapTrack?) = Unit
    override suspend fun play() = Unit
    override fun pause(on: Boolean) = Unit
    override fun stay(wanted: Float) = wanted
    override fun close() = Unit
  }
}

/** Plays with ExoPlayer, which gives way to calls and to headphones that are pulled out. */
@Stable
@OptIn(UnstableApi::class)
class ExoRecapMusic(private val context: Context) : RecapMusic {
  override var tracks by mutableStateOf(emptyList<RecapTrack>())
    private set
  override var chosen by mutableStateOf<RecapTrack?>(null)
    private set
  private var player: ExoPlayer? = null
  private var playing: RecapTrack? = null
  private var isPaused = true
  private var isClosed = false
  private val preferences by lazy { context.getSharedPreferences("recaps", Context.MODE_PRIVATE) }

  override fun choose(track: RecapTrack?) {
    chosen = track
    preferences.edit { putString(CHOSEN, track?.id) }
  }

  override suspend fun play() {
    if (tracks.isEmpty()) {
      val (all, last) = withContext(Dispatchers.IO) { RecapTrack.all(context) to preferences.getString(CHOSEN, null) }
      tracks = all
      chosen = all.firstOrNull { it.id == last }
    }
    val track = chosen
    if (track == playing) return
    stop()
    if (track == null) return
    val loop = try {
      withContext(Dispatchers.Default) { RecapLoop.read(context, track) }
    } catch (_: IOException) {
      return
    } catch (_: IllegalStateException) {
      // The decoder's word for a file it cannot read.
      return
    }
    if (isClosed || chosen != track) return
    playing = track
    player = ExoPlayer.Builder(context).setHandleAudioBecomingNoisy(true).build().apply {
      setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
      repeatMode = Player.REPEAT_MODE_ONE
      volume = VOLUME
      setMediaSource(ProgressiveMediaSource.Factory(DataSource.Factory { ByteArrayDataSource(loop) }).createMediaSource(MediaItem.fromUri("memory:${track.id}".toUri())))
      prepare()
      playWhenReady = !isPaused
    }
  }

  override fun pause(on: Boolean) {
    isPaused = on
    player?.playWhenReady = !on
  }

  override fun stay(wanted: Float): Float {
    val track = playing ?: return wanted
    val at = player?.takeIf { it.isPlaying } ?: return wanted
    return track.fitting(at.currentPosition + RecapLoop.CUT * 1000.0 / RecapTrack.RATE, wanted.toDouble()).toFloat()
  }

  override fun close() {
    isClosed = true
    stop()
  }

  private fun stop() {
    player?.release()
    player = null
    playing = null
  }

  private companion object {
    const val CHOSEN = "music"
    const val VOLUME = .8f
  }
}

/** A loop out of its file, as a WAV that follows itself without a gap. */
internal object RecapLoop {
  /** Every file holds its loop and half a second more of the same, so it is cut where a decoder's silence at the start has ended. */
  const val CUT = 11_025
  private const val WAIT_US = 10_000L

  suspend fun read(context: Context, track: RecapTrack): ByteArray {
    val sound = ByteBuffer.allocate((CUT + track.samples) * 2).order(ByteOrder.LITTLE_ENDIAN)
    val extractor = MediaExtractor()
    try {
      context.assets.openFd("${RecapTrack.FOLDER}/${track.id}.mp3").use { extractor.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
      val format = extractor.getTrackFormat(0)
      extractor.selectTrack(0)
      val codec = MediaCodec.createDecoderByType(checkNotNull(format.getString(MediaFormat.KEY_MIME)))
      try {
        codec.configure(format, null, null, 0)
        codec.start()
        decode(extractor, codec, sound)
      } finally {
        codec.release()
      }
    } finally {
      extractor.release()
    }
    if (sound.hasRemaining()) throw IOException("${track.id} is shorter than its loop")
    return wav(sound.array(), CUT * 2, track.samples * 2)
  }

  private suspend fun decode(extractor: MediaExtractor, codec: MediaCodec, into: ByteBuffer) {
    val info = MediaCodec.BufferInfo()
    var isRead = false
    while (into.hasRemaining()) {
      currentCoroutineContext().ensureActive()
      if (!isRead) {
        val k = codec.dequeueInputBuffer(WAIT_US)
        if (k >= 0) {
          val size = extractor.readSampleData(checkNotNull(codec.getInputBuffer(k)), 0)
          isRead = size < 0
          codec.queueInputBuffer(k, 0, maxOf(size, 0), maxOf(extractor.sampleTime, 0), if (isRead) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
          extractor.advance()
        }
      }
      val k = codec.dequeueOutputBuffer(info, WAIT_US)
      if (k >= 0) {
        checkNotNull(codec.getOutputBuffer(k)).let { out ->
          out.position(info.offset).limit(info.offset + minOf(info.size, into.remaining()))
          into.put(out)
        }
        codec.releaseOutputBuffer(k, false)
        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
      }
    }
  }

  /** One channel, 16 bits. */
  fun wav(sound: ByteArray, from: Int, size: Int): ByteArray = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN).apply {
    put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
    putInt(RecapTrack.RATE).putInt(RecapTrack.RATE * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(size)
    put(sound, from, size)
  }.array()
}
