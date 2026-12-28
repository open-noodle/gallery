package de.opennoodle.gallery.feature.memories

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class MemoryPlayTest {
  private val pictures = DrawnPictures()
  private val one = memory("one", photo("a"), photo("b"))
  private val two = memory("two", photo("c"))
  private fun play(at: Int = 0, photo: Int = 0) = MemoryPlay(listOf(one, two), at, photo, null, pictures)
  private fun names(shots: List<Shot>) = shots.map { it.details.name }

  @Test
  fun `one photo after another, then the next memory, then the end`() {
    val play = play()
    assertEquals(Step.Photo(1), play.step(1))
    play.now!!.at = 1
    assertEquals(Step.Memory(1, false), play.step(1))
    play.at = 1
    assertEquals(Step.Memory(2, false), play.step(1))
    play.at = 2
    assertTrue(play.isAtEnd)
    assertEquals(null, play.now)
    assertEquals(Step.Again, play.step(1))
    assertEquals("back from the end", Step.Memory(1, true), play.step(-1))
    assertEquals("its card is the last one's", two.id, play.card.id)
  }

  @Test
  fun `back to the photo before, the last of the memory before, and no further`() {
    val play = play(1)
    assertEquals(Step.Memory(0, true), play.step(-1))
    play.rewind(0, atLast = true)
    play.at = 0
    assertEquals(1, play.photo)
    assertEquals(Step.Photo(0), play.step(-1))
    play.now!!.at = 0
    assertEquals(Step.Again, play.step(-1))
  }

  @Test
  fun `what comes next is found across memories, and what was before`() {
    val play = play()
    assertEquals(listOf("b.jpg", "c.jpg"), names(play.ahead(2)))
    assertNull(play.before())
    play.now!!.at = 1
    assertEquals(listOf("c.jpg"), names(play.ahead(2)))
    play.at = 1
    assertEquals(0, play.ahead(2).size)
    assertEquals("b.jpg", play.before()!!.shot.details.name)
    play.at = 2
    assertEquals(0, play.ahead(2).size)
  }

  @Test
  fun `a collage is one step either way, and what comes is all of it`() {
    val play = MemoryPlay(listOf(collage(), two), 0, 0, null, pictures, isCollage = true)
    assertTrue(play.fit(.46))
    val reel = play.now!!
    assertEquals(listOf(1, 1, 1, 3, 1), reel.slides.map { it.shots.size })
    reel.at = 2
    assertEquals(listOf("collage 4.jpg", "collage 5.jpg", "collage 6.jpg"), names(play.ahead(2)))
    assertEquals(3, play.following()!!.shots.size)
    reel.at = 3
    assertEquals(3, play.photo)
    assertEquals(listOf("collage 7.jpg", "c.jpg"), names(play.ahead(2)))
    reel.at = 4
    assertEquals(6, play.photo)
    assertEquals(3, play.before()!!.shots.size)
    assertEquals(Step.Memory(1, false), play.step(1))
  }

  @Test
  fun `what was seen stays when the screen turns, with the time that has passed`() {
    val play = MemoryPlay(listOf(collage()), 0, 5, null, pictures, isCollage = true)
    play.now!!.shot.t = .4f
    play.fit(.46)
    assertEquals("its slide, from its first photo", 3, play.photo)
    assertEquals(3, play.now!!.slide.shots.size)
    assertEquals(.4f, play.now!!.shot.t, 0f)
    assertFalse("the same shape again", play.fit(.46))
    play.fit(1.4)
    assertEquals(3, play.photo)
    assertEquals(1, play.now!!.slide.shots.size)
  }

  @Test
  fun `turned off, they come one at a time`() {
    val play = MemoryPlay(listOf(collage()), 0, 0, null, pictures)
    assertFalse(play.fit(.46))
    assertEquals(7, play.now!!.slides.size)
  }

  @Test
  fun `a place that does not exist any more is the nearest one`() {
    assertEquals(1, play(0, 99).photo)
    assertEquals(0, play(0, -3).photo)
    assertEquals(2, play(99).at)
    assertEquals(0, play(2).photo)
  }

  @Test
  fun `a memory begins at its first photo, with nothing of its time gone`() {
    val play = play()
    play.now!!.at = 1
    play.now!!.shot.t = .7f
    play.reel(1)!!.shot.t = 1.2f
    play.rewind(1)
    play.rewind(0)
    assertEquals(0f, play.reel(1)!!.shot.t, 0f)
    assertEquals(0, play.now!!.at)
  }

  @Test
  fun `one that cannot be had is known not to come`() = runBlocking {
    pictures.missing = setOf(id("a"))
    pictures.inMemory = false
    val shot = play().now!!.shot
    shot.load(1000)
    assertTrue(shot.failed)
    assertNull(shot.best)
    pictures.missing = emptySet()
    shot.load(1000)
    assertFalse(shot.failed)
    assertTrue(shot.best === shot.sharp && shot.sharp != null)
    shot.drop()
    assertNull(shot.sharp)
  }

  @Test
  fun `a photo fills the page where little of it is lost, and a film never loses any`() {
    val (w, h) = 1080f to 2400f
    assertEquals("a tall photo", h * .5f, restWidth(.5f, w, h, isFilm = false), .5f)
    assertEquals("a lying one is larger than it fits", w * 1.14f, restWidth(1.5f, w, h, false), .5f)
    assertEquals("a film fits", w, restWidth(1.5f, w, h, true), .5f)
    assertEquals("a panorama is never larger than the page", true, restWidth(5f, w, h, false) <= w * 1.14f + 1)
    for (ratio in listOf(.2f, .45f, .75f, 1f, 1.33f, 1.78f, 5f)) {
      assertTrue(restWidth(ratio, w, h, true).let { it <= w + 1 && it / ratio <= h + 1 })
      val pw = restWidth(ratio, w, h, false)
      assertTrue("$ratio", pw >= w - 1 || pw / ratio >= h - 1)
    }
  }

  @Test
  fun `the shape of a photo nobody measured is its picture's`() {
    val play = MemoryPlay(listOf(memory("m", photo("x", width = null, height = null))), 0, 0, null, pictures)
    val shot = play.now!!.shot
    assertEquals(0f, shot.ratio, 0f)
    assertTrue(abs(shot.shape(shot.best!!) - .75f) < .01f)
  }

  @Test
  fun `the small picture is loaded where there is none at all`() = runBlocking {
    pictures.inMemory = false
    pictures.waits = CompletableDeferred(Unit)
    val shot = play().now!!.shot
    shot.loadSmall()
    assertEquals("nothing as large as the screen", 0, pictures.full.size)
  }
}
