package de.opennoodle.gallery.feature.memories

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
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
import androidx.media3.common.PlaybackException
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

/** What can play under a recap. [id] is kept of the choice. */
sealed interface RecapSong {
  val id: String
}

/** A music file of the user's. It stays where it is. */
data class OwnSong(val uri: Uri, val name: String) : RecapSong {
  override val id get() = ID

  companion object {
    const val ID = "own"
  }
}

/** One of the loops under a recap, [samples] long at 44.1 kHz. A page turns after [beats]. The loops of a [set] are folded away in the list. */
data class RecapTrack(override val id: String, val bpm: Int, val samples: Int, val beats: Int = 2, val set: String? = null) : RecapSong {
  /** How long a page stays that begins [position] ms into the loop, so that it ends on a beat pages turn on and near [wanted]. */
  fun fitting(position: Double, wanted: Double): Double {
    // Not 60 / bpm: a loop is a whole number of samples, so its beats are a hair off.
    val length = samples * 1000.0 / RATE
    val step = length / (length * bpm / 60_000).roundToLong() * beats
    return ((position + wanted) / step).roundToLong() * step - position
  }

  companion object {
    const val RATE = 44_100

    fun all(context: Context): List<RecapTrack> {
      val list = JSONArray(context.assets.open("$FOLDER/tracks.json").use { it.readBytes().decodeToString() })
      return List(list.length()) {
        list.getJSONObject(it).run { RecapTrack(getString("id"), getInt("bpm"), getInt("samples"), getInt("beats"), if (has("set")) getString("set") else null) }
      }
    }

    internal const val FOLDER = "recap-music"
  }
}

/** The music under a recap or a memory: what was chosen last on this phone, for each its own. Until then a loop, unless another app plays. Main thread. */
interface RecapMusic {
  /** Without any there is no music to choose. */
  val tracks: List<RecapTrack>
  val own: OwnSong?

  /** The user's file could not be read or played. */
  val hasFailed: Boolean
  val chosen: RecapSong?
  fun choose(song: RecapSong?)

  /** The loop that suits what is shown, where one is picked. */
  val suited: RecapTrack?

  /** That is what plays, now and for whatever is shown next. */
  val isPicked: Boolean

  /** The loop [track] suits what is shown from now on. */
  fun suggest(track: String)
  fun choosePicked()

  /** Takes a file of the user's in place of the one before, and chooses it. */
  suspend fun add(uri: Uri)

  /** Reads what there is and was chosen, and plays that. It returns once [chosen] plays, and is called again after every choice. */
  suspend fun play()
  fun pause(on: Boolean)

  /** How long the page that begins now stays: [wanted] ms, or a little more or less so that it turns on the beat. */
  fun stay(wanted: Float): Float
  fun close()

  object None : RecapMusic {
    override val tracks = emptyList<RecapTrack>()
    override val own: OwnSong? = null
    override val hasFailed = false
    override val chosen: RecapSong? = null
    override fun choose(song: RecapSong?) = Unit
    override val suited: RecapTrack? = null
    override val isPicked = false
    override fun suggest(track: String) = Unit
    override fun choosePicked() = Unit
    override suspend fun add(uri: Uri) = Unit
    override suspend fun play() = Unit
    override fun pause(on: Boolean) = Unit
    override fun stay(wanted: Float) = wanted
    override fun close() = Unit
  }
}

/** What a recap begins with. [kept] is the id of the last choice: empty for no music, null before there was one. */
internal fun firstSong(kept: String?, tracks: List<RecapTrack>, own: OwnSong?, othersPlay: Boolean): RecapSong? = when (kept) {
  null -> if (othersPlay) null else tracks.firstOrNull { it.id == "finish" }
  OwnSong.ID -> own
  else -> tracks.firstOrNull { it.id == kept }
}

/** Kept in place of a song's id. */
internal const val PICKED = "picked"

/** Whether it begins with what suits, rather than with [firstSong]. */
internal fun beginsPicked(kept: String?, othersPlay: Boolean) = if (kept == null) !othersPlay else kept == PICKED

/**
 * Plays with ExoPlayer, which gives way to calls and to headphones that are pulled out. The choice is kept under [key]. With [picks] a loop
 * is picked for each thing that is shown ([suggest]) until something is chosen.
 */
@Stable
@OptIn(UnstableApi::class)
class ExoRecapMusic(private val context: Context, private val key: String = "music", private val picks: Boolean = false) : RecapMusic {
  override var tracks by mutableStateOf(emptyList<RecapTrack>())
    private set
  override var own by mutableStateOf<OwnSong?>(null)
    private set
  override var hasFailed by mutableStateOf(false)
    private set
  override var chosen by mutableStateOf<RecapSong?>(null)
    private set
  override var isPicked by mutableStateOf(false)
    private set
  private var suits by mutableStateOf<String?>(null)
  override val suited: RecapTrack? get() = tracks.firstOrNull { it.id == suits }
  private var player: ExoPlayer? = null
  private var playing: RecapSong? = null
  private var isPaused = true
  private var isClosed = false
  private val preferences by lazy { context.getSharedPreferences("recaps", Context.MODE_PRIVATE) }

  override fun choose(song: RecapSong?) {
    isPicked = false
    chosen = song
    preferences.edit { putString(key, song?.id.orEmpty()) }
  }

  override fun suggest(track: String) {
    suits = track
    if (isPicked) chosen = suited
  }

  override fun choosePicked() {
    isPicked = true
    chosen = suited
    preferences.edit { putString(key, PICKED) }
  }

  override suspend fun add(uri: Uri) {
    val before = own
    val name = try {
      withContext(Dispatchers.IO) {
        // Without it the file is gone when the app is started again.
        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        nameOf(uri)
      }
    } catch (_: SecurityException) {
      hasFailed = true
      return
    }
    if (before != null && before.uri != uri) letGo(before.uri)
    hasFailed = false
    val song = OwnSong(uri, name)
    own = song
    preferences.edit { putString(SONG, uri.toString()).putString(SONG_NAME, name) }
    // The same file again is no other choice, and may have failed before.
    if (playing == song) stop()
    choose(song)
  }

  private fun nameOf(uri: Uri): String {
    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    return (name ?: uri.lastPathSegment ?: uri.toString()).substringBeforeLast('.')
  }

  private fun letGo(uri: Uri) {
    try {
      context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    } catch (_: SecurityException) {
      // It was taken back already.
    }
  }

  /** It was moved, deleted, or is no music. */
  private fun failed() {
    stop()
    own?.let { letGo(it.uri) }
    own = null
    hasFailed = true
    preferences.edit { remove(SONG).remove(SONG_NAME) }
    choose(null)
  }

  override suspend fun play() {
    if (tracks.isEmpty()) {
      val (all, last) = withContext(Dispatchers.IO) { RecapTrack.all(context) to preferences.getString(key, null) }
      own = preferences.getString(SONG, null)?.let { OwnSong(it.toUri(), preferences.getString(SONG_NAME, null) ?: it) }
      tracks = all
      val othersPlay = context.getSystemService(AudioManager::class.java).isMusicActive
      isPicked = picks && beginsPicked(last, othersPlay)
      chosen = if (isPicked) suited else firstSong(last, all, own, othersPlay)
    }
    val song = chosen
    if (song == playing) return
    stop()
    when (song) {
      null -> return
      is OwnSong -> play(song) { setMediaItem(MediaItem.fromUri(song.uri)) }
      is RecapTrack -> play(song)
    }
  }

  private suspend fun play(track: RecapTrack) {
    val loop = try {
      withContext(Dispatchers.Default) { RecapLoop.read(context, track) }
    } catch (_: IOException) {
      return
    } catch (_: IllegalStateException) {
      // The decoder's word for a file it cannot read.
      return
    }
    if (isClosed || chosen != track) return
    val source = ProgressiveMediaSource.Factory(DataSource.Factory { ByteArrayDataSource(loop) }).createMediaSource(MediaItem.fromUri("memory:${track.id}".toUri()))
    play(track) { setMediaSource(source) }
  }

  private fun play(song: RecapSong, load: ExoPlayer.() -> Unit) {
    playing = song
    player = ExoPlayer.Builder(context).setHandleAudioBecomingNoisy(true).build().apply {
      setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
      repeatMode = Player.REPEAT_MODE_ONE
      volume = VOLUME
      addListener(object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
          if (playing == song && song is OwnSong) failed()
        }
      })
      load()
      prepare()
      playWhenReady = !isPaused
    }
  }

  override fun pause(on: Boolean) {
    isPaused = on
    player?.playWhenReady = !on
  }

  override fun stay(wanted: Float): Float {
    // The beat of the user's own is not known.
    val track = playing as? RecapTrack ?: return wanted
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
    const val SONG = "song"
    const val SONG_NAME = "song-name"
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
