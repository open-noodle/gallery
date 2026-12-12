package de.opennoodle.gallery.core.rest.extras

import de.opennoodle.gallery.core.model.RemoteId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `mobile/test/gallery/video_faces/video_moments_test.dart`, group "moments". */
class MomentsTest {
  private val a = RemoteId.parse("00000000-0000-4000-8000-00000000000a")!!
  private val b = RemoteId.parse("00000000-0000-4000-8000-00000000000b")!!
  private val box = MomentBox(.25f, .1f, .5f, .6f)

  private fun moment(face: RemoteId, time: Double, score: Double = .8, isBest: Boolean = false) = VideoMoment(face, time, score, isBest, box)

  @Test
  fun `merge across faces in time order`() {
    val merged = mergeMoments(listOf(listOf(moment(a, 8.5), moment(a, 33.5)), listOf(moment(b, 31.5))))
    assertEquals(listOf("$a:8.5", "$b:31.5", "$a:33.5"), merged.map { it.key })
  }

  @Test
  fun `star one moment, the best view the detector was surest of`() {
    val moments = listOf(moment(a, 8.5, .8, true), moment(b, 31.5, .9, true), moment(b, 33.5, .95))
    assertEquals("$b:31.5", starredMoment(moments))
    assertNull(starredMoment(listOf(moment(a, 1.0))))
  }

  @Test
  fun `times read as the player shows them`() {
    assertEquals("0:00", momentTime(0.0))
    assertEquals("0:09", momentTime(9.9))
    assertEquals("1:05", momentTime(65.0))
    assertEquals("1:02:05", momentTime(3725.4))
  }

  @Test
  fun `a position more than 2 s from the moment has left it`() {
    assertFalse(hasLeftMoment(31_700, 31.5))
    assertTrue(hasLeftMoment(40_000, 31.5))
  }

  @Test
  fun `the box is the frame fractions of the picture it is drawn on`() {
    org.junit.Assert.assertArrayEquals(floatArrayOf(100f, 20f, 200f, 120f), box.within(400f, 200f), .001f)
  }
}
