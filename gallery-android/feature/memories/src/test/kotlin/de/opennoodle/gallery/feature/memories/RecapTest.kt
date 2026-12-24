package de.opennoodle.gallery.feature.memories

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.Recap
import de.opennoodle.gallery.core.api.RecapPeriod
import de.opennoodle.gallery.core.api.RecapPlace
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import de.opennoodle.gallery.ui.motion.MEMORY_STAY_MILLIS
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/** What needs no screen. The same cases as the web's `recap.spec.ts` and the iOS app's `RecapTests`. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RecapTest {
  private val context = ApplicationProvider.getApplicationContext<Context>()

  private fun words(language: String = "en", year: Int? = 2025, region: String = "US", is24: Boolean = false): RecapWords {
    val configuration = Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) }
    return RecapWords(StringsLoader(context).load(configuration), year, is24, Locale.Builder().setLanguage(language).setRegion(region).build())
  }

  private fun String.plain() = replace(Regex("[\\u00a0\\u202f]"), " ")

  // Words

  @Test
  fun `a day is the day it was, and only a recap of more than one year says which`() {
    val day = LocalDate.of(2025, 1, 1)
    assertEquals(listOf("January 1", "January 1, 2025", "1. Januar"), listOf(words().day(day), words(year = null).day(day), words("de").day(day)))
  }

  @Test
  fun `a period is a month of a year, and a year of all time`() {
    assertEquals(listOf("July", "Jul", "J"), RecapWords.MonthWidth.entries.map { words().period(7, it) })
    assertEquals("2019", words(year = null).period(2019))
  }

  @Test
  fun `an hour is told as the phone tells the time`() {
    assertEquals("5 PM", words().hour(17).plain())
    assertEquals("17", words(is24 = true).hour(17))
    assertEquals("17 Uhr", words("de", is24 = true).hour(17).plain())
  }

  @Test
  fun `distances are in the reader's units, and lengths in hours or minutes`() {
    assertEquals("7.800 km", words("de", region = "DE").distance(7800).plain())
    assertEquals("whoever reads English in Germany has kilometres", "7,800 km", words(region = "DE").distance(7800).plain())
    assertEquals("4,847 mi", words().distance(7800).plain())
    assertEquals(listOf("30 minutes", "2 hours", "1 minute"), listOf(1800.0, 7200.0, 5.0).map { words().length(it) })
  }

  @Test
  fun `the year before is compared, where there is one that differs`() {
    fun change(count: Int, before: Int?) = words().change(Recap(2025, count = count, previousCount = before))
    assertEquals("30% more than the year before", change(1300, 1000))
    assertEquals("10% less than the year before", change(900, 1000))
    for (before in listOf(null, 0, 1000)) assertNull(change(1001, before))
  }

  @Test
  fun `travels say countries only where there are several`() {
    assertEquals(RecapWords.Said("4 Länder", "9 Städte · 3 Reisen"), words("de").travels(Recap(2025, countryCount = 4, cityCount = 9, tripCount = 3)))
    assertEquals(RecapWords.Said("1 city", ""), words().travels(Recap(2025, countryCount = 1, cityCount = 1)))
  }

  @Test
  fun `records that are not there are left out`() {
    assertEquals(emptyList<Any>(), words().records(Recap(2025)))
    assertEquals(listOf("14 days", "2 hours"), words().records(Recap(2025, longestStreak = 14, videoSeconds = 7200.0)).map { it.title })
  }

  // Parts

  @Test
  fun `photos are spread over the recap, and each is there once`() {
    val recap = Recap(2025, periods = (1..12).map { RecapPeriod(it, 1, shot("$it")) }, firstPhoto = shot("1"), lastPhoto = shot("20"))
    assertEquals(listOf("1", "4", "7", "10").map(::id), recap.spread(4).map { it.photo.id })
    assertEquals(13, recap.spread(50).size)
    assertEquals(0, Recap(2025).spread(4).size)
  }

  @Test
  fun `every day of the year has a dot`() {
    val leap = Recap(2024, days = listOf(LocalDate.of(2024, 1, 1), LocalDate.of(2024, 12, 31))).dots()
    assertEquals(listOf(366, 2), listOf(leap.size, leap.count { it }))
    assertTrue(leap.first() && leap.last())
    assertEquals(365 to 0, Recap(2025).dots().size to Recap(null).dots().size)
  }

  // The map

  private val hamburg = RecapPlace(city = "Hamburg", latitude = 53.55, longitude = 9.99)
  private val vik = RecapPlace(city = "Vík", latitude = 63.42, longitude = -19.0)
  private val box = Size(400f, 600f)

  @Test
  fun `the map holds every place, with room around it`() {
    val map = RecapMap(listOf(hamburg, vik), box, 60f)
    for (place in listOf(hamburg, vik)) assertTrue(Rect(59.9f, 59.9f, 340.1f, 540.1f).contains(map.point(place)))
    assertTrue(map.point(vik).x < map.point(hamburg).x && map.point(vik).y < map.point(hamburg).y)
  }

  @Test
  fun `one place is in the middle`() {
    assertEquals(0f, (RecapMap(listOf(hamburg), box, 60f).point(hamburg) - Offset(200f, 300f)).getDistance(), .01f)
  }

  @Test
  fun `both sides of the date line lie side by side`() {
    val fiji = RecapPlace(latitude = -17.8, longitude = 178.0)
    val samoa = RecapPlace(latitude = -13.8, longitude = -171.8)
    val map = RecapMap(listOf(fiji, samoa), box, 60f)
    assertTrue(map.isPacific && map.point(fiji).x < map.point(samoa).x)
    assertFalse(RecapMap(listOf(hamburg, RecapPlace(latitude = 21.0, longitude = -157.0)), box, 60f).isPacific)
  }

  @Test
  fun `a place is named away from the line home, where its name fits`() {
    for ((name, x, isLeft) in listOf(Triple("Vík", 60f, true), Triple("Flåm", 300f, false), Triple("Vík", 20f, false), Triple("Flåm", 390f, true), Triple("Llanfairpwllgwyngyllgogerychwyrndrobwll", 100f, false))) {
      assertEquals("$name at $x", isLeft, RecapMap.isNamedOnLeft(name, x, 200f, 400f))
    }
    assertFalse("there is no line", RecapMap.isNamedOnLeft("Vík", 100f, null, 400f))
  }

  @Test
  fun `the coasts are there`() {
    val coasts = RecapMap.coasts(context)
    assertTrue(coasts.size > 100 && coasts.all { it.size % 2 == 0 && it.size >= 6 })
  }

  // The clock

  private fun RecapPlay.run(millis: Int) = repeat(millis / 50) { tick(50f) }

  @Test
  fun `a page has its time, and the last one stays`() {
    val play = RecapPlay(3)
    play.run(MEMORY_STAY_MILLIS - 200)
    assertEquals(0, play.page)
    assertTrue(play.progress > .9f && play.fill(0) == play.progress && play.fill(1) == 0f)
    play.run(400)
    assertEquals(1, play.page)
    assertEquals(1f, play.fill(0))
    play.run(20_000)
    assertEquals(2, play.page)
    assertTrue(play.isLast && !play.isRunning && play.fill(2) == 1f)
  }

  @Test
  fun `whatever holds it holds it`() {
    val holds = listOf<RecapPlay.() -> Unit>({ isPaused = true }, { isHeld = true }, { isHeard = true }, { isCovered = true }, { isAway = true })
    for (hold in holds) RecapPlay(3).let { play ->
      play.hold()
      play.run(20_000)
      assertEquals(0 to 0f, play.page to play.progress)
      play.go(1)
      assertEquals("whoever turns the page still can", 1, play.page)
    }
  }

  @Test
  fun `there is nothing before the first page or after the last`() {
    val play = RecapPlay(2)
    play.run(1_000)
    play.go(-1)
    assertEquals("it starts again", 0 to 0f, play.page to play.progress)
    play.go(1)
    play.go(1)
    assertEquals(1, play.page)
    assertEquals("one of an older recap", 1, RecapPlay(2, page = 9).page)
  }

  /** The pages wait for the choice and the music does not; whatever stops the pages otherwise stops it too. */
  @Test
  fun `the music is heard while it is chosen`() {
    val play = RecapPlay(3)
    assertFalse(play.isSilent)
    play.isPaused = true
    assertTrue(play.isSilent)
    play.isChoosing = true
    assertFalse(play.isSilent)
    play.run(20_000)
    assertEquals(0, play.page)
    play.isAway = true
    assertTrue(play.isSilent)
  }

  @Test
  fun `music says how long a page stays`() {
    val play = RecapPlay(4) { 3_000f }
    play.run(MEMORY_STAY_MILLIS + 100)
    assertEquals("the first began without it", 1, play.page)
    play.run(2_800)
    assertEquals(1, play.page)
    play.run(200)
    assertEquals(2, play.page)
  }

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
        val stay = track.fitting(position, 5_000.0)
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
  fun `a stall does not take a page with it`() {
    val play = RecapPlay(2)
    play.tick(60_000f)
    assertEquals(0, play.page)
  }

  // The poster

  @Test
  fun `the shared poster is whole, in every corner, and there is none without its photos`() = runTest {
    val recap = Recap(2025, count = 1302, countryCount = 3, periods = (1..6).map { RecapPeriod(it, 1, shot("p$it")) })
    val pictures = DrawnPictures()
    val poster = RecapPoster(recap, words(), false).file(pictures)!!
    assertEquals(1080 to 1290, poster.width to poster.height)
    for ((x, y) in listOf(0 to 0, 1079 to 0, 0 to 1289, 1079 to 1289)) assertEquals(Color.WHITE, poster.getPixel(x, y))
    assertTrue("a photo is on it", poster.getPixel(300, 300) != Color.WHITE)
    assertEquals(Bitmap.Config.ARGB_8888, poster.config)
    pictures.missing = setOf(id("p3"))
    assertNull(RecapPoster(recap, words(), false).file(pictures))
    assertNull(RecapPoster(Recap(2025), words(), false).file(DrawnPictures()))
  }
}
