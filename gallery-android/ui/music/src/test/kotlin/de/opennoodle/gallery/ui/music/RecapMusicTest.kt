package de.opennoodle.gallery.ui.music

import android.content.Context
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import kotlin.math.abs
import kotlin.math.roundToLong

/** The same cases as the iOS app's `RecapMusicTests`. */
@RunWith(AndroidJUnit4::class)
class RecapMusicTest {
  private val context = ApplicationProvider.getApplicationContext<Context>()

  @Test
  fun `every track has its file, and a page ends on a beat of it`() {
    val tracks = RecapTrack.all(context)
    assertEquals(context.assets.list("recap-music")!!.toSet(), (tracks.map { "${it.id}.mp3" } + "tracks.json").toSet())
    for (track in tracks) {
      val beats = track.samples / 44_100.0 * track.bpm / 60
      assertEquals("${track.id} is whole bars", 0.0, beats.roundToLong() % (4.0 * track.beats), 0.0)
      val step = track.samples / 44.1 / beats.roundToLong() * track.beats
      assertEquals(track.beats * 60_000.0 / track.bpm, step, 1.0)
      for (position in listOf(0.0, 1_300.0, 17_000.0)) {
        val stay = track.beat.fitting(position / 1000, 5.0) * 1000
        assertTrue(abs(stay - 5_000) <= step / 2 + 1e-6)
        assertEquals(0.0, abs((position + stay) / step - ((position + stay) / step).roundToLong()), 1e-6)
      }
    }
  }

  @Test
  fun `music begins by itself, unless another app plays or it was turned off`() {
    val tracks = RecapTrack.all(context)
    val own = OwnSong("content://songs/1".toUri(), "ours")
    assertEquals("finish", firstSong(null, tracks, null, othersPlay = false)?.id)
    assertNull(firstSong(null, tracks, null, othersPlay = true))
    assertNull(firstSong("", tracks, own, othersPlay = false))
    assertEquals("neon", firstSong("neon", tracks, own, othersPlay = true)?.id)
    assertEquals(own, firstSong(OwnSong.ID, tracks, own, othersPlay = true))
    assertNull("a song that is gone is no song", firstSong(OwnSong.ID, tracks, null, othersPlay = false))
  }

  @Test
  fun `a memory begins with the loop that suits it, unless another app plays or something was chosen`() {
    assertTrue(beginsPicked(null, othersPlay = false))
    assertFalse(beginsPicked(null, othersPlay = true))
    assertTrue("what was chosen plays", beginsPicked(PICKED, othersPlay = true))
    assertFalse(beginsPicked("", othersPlay = false))
    assertFalse(beginsPicked("neon", othersPlay = false))
  }

  @Test
  fun `the memories' music is no choice for the recaps`() {
    val kept = context.getSharedPreferences("recaps", Context.MODE_PRIVATE)
    val music = ExoRecapMusic(context, "memory-music", picks = true)
    music.choose(RecapTrack("neon", 112, 755_968))
    assertEquals("neon" to null, kept.getString("memory-music", null) to kept.getString("music", null))
    music.choosePicked()
    assertEquals(PICKED, kept.getString("memory-music", null))
    assertTrue(music.isPicked)
    music.choose(null)
    assertFalse(music.isPicked)
  }

  @Test
  fun `a loop is handed on as a WAV file`() {
    val wav = RecapLoop.wav(ByteArray(12) { it.toByte() }, 4, 8)
    assertEquals(52, wav.size)
    assertEquals("RIFF" to "WAVEfmt ", wav.decodeToString(0, 4) to wav.decodeToString(8, 16))
    assertEquals((4..11).toList(), wav.drop(44).map { it.toInt() })
  }

  @Test
  fun `a film is sent the very file, and a clock leads a silent one`() = runTest {
    val music = ExoRecapMusic(context, "film-music")
    for (track in RecapTrack.all(context)) {
      music.choose(track)
      assertArrayEquals(context.assets.open("recap-music/${track.id}.mp3").use { it.readBytes() }, music.file(40_000_000))
    }
    assertThrows(IOException::class.java) { runBlocking { music.file(1_000) } }
    music.choose(null)
    assertNull(music.file(1_000))
    assertNull(music.position(3.0))
  }

  @Test
  fun `a song that is gone is said to be`() = runTest {
    val music = ExoRecapMusic(context, "film-music")
    music.choose(OwnSong("content://nobody/1".toUri(), "ours"))
    assertThrows(IOException::class.java) { runBlocking { music.file(1_000) } }
  }

  @Test
  fun `a file is read up to its limit and no further`() {
    val song = ByteArray(200_000) { it.toByte() }
    assertArrayEquals(song, song.inputStream().readUpTo(200_000))
    assertThrows(IOException::class.java) { song.inputStream().readUpTo(199_999) }
  }

  @Test
  fun `a film goes on when its song begins again`() {
    // The same cases as the iOS app's RecapMusicTests.
    for ((now, last, position) in listOf(Triple(.0, .0, .0), Triple(.5, .45, .5), Triple(.1, 5.9, 6.1), Triple(5.9, 6.0, 5.9), Triple(2.0, 13.9, 14.0), Triple(.0, 12.0, 12.0))) {
      assertEquals(position, songPosition(now, 6.0, last), 1e-9)
    }
  }
}
