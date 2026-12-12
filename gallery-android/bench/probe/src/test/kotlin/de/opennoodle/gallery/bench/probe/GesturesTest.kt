package de.opennoodle.gallery.bench.probe

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.abs

class GesturesTest {
  private class Clock : FrameClock {
    override var now = 0L
    var stopAfter = Int.MAX_VALUE
    private var frames = 0
    override suspend fun frame(): Long {
      if (frames++ == stopAfter) throw CancellationException("scene stopped")
      now += 8
      return now
    }
  }

  private val clock = Clock()
  private val touches = mutableListOf<Touch>()
  private var rests = 0L
  private val gestures = Gestures(
    area = { Area(0f, 0f, 1000f, 2000f) }, density = 2f, longPressMs = 400, clock = clock,
    rest = { rests += it }, touch = { touches += it }, back = { backs += it },
  )
  private val backs = mutableListOf<Back>()

  private fun actions() = touches.map { it.action }

  @Test
  fun `a drag is down, one move a frame, and up exactly where it ends`() = runTest {
    gestures.drag(Point(100f, 1500f), Point(100f, 500f), 80)
    assertEquals(TouchAction.Down, actions().first())
    assertEquals(TouchAction.Up, actions().last())
    assertEquals(10, touches.count { it.action == TouchAction.Move })
    assertEquals(Point(100f, 500f), touches.last().points.single())
    assertEquals(Point(100f, 500f), touches[touches.size - 2].points.single())
  }

  @Test
  fun `a gesture cut short is cancelled, so the next scene does not start with a finger down`() = runTest {
    clock.stopAfter = 3
    try {
      gestures.drag(Point(0f, 0f), Point(0f, 100f), 80)
      fail("cancellation swallowed")
    } catch (_: CancellationException) {
    }
    assertEquals(TouchAction.Cancel, actions().last())
  }

  @Test
  fun `a pinch has two fingers, centred, from one span to the other`() = runTest {
    gestures.pinch(1000f, 400f, 160)
    assertEquals(listOf(TouchAction.Down, TouchAction.PointerDown), actions().take(2))
    assertEquals(listOf(TouchAction.PointerUp, TouchAction.Up), actions().takeLast(2))
    fun span(t: Touch) = abs(t.points[0].y - t.points[1].y)
    val moves = touches.filter { it.action == TouchAction.Move }
    assertTrue(moves.all { it.points.size == 2 && it.points[0].y + it.points[1].y == 2000f })
    assertEquals(400f, span(moves.last()), .01f)
    assertEquals(1000f, span(touches[1]), .01f)
    assertEquals(1, touches.first().points.size)
  }

  @Test
  fun `flings go up, then one comes back, each with time to run out`() = runTest {
    gestures.flings(3)
    val downs = touches.filter { it.action == TouchAction.Down }
    val ups = touches.filter { it.action == TouchAction.Up }
    assertEquals(4, downs.size)
    assertTrue(downs.zip(ups).take(3).all { (d, u) -> d.points[0].y > u.points[0].y })
    assertTrue(downs[3].points[0].y < ups[3].points[0].y)
    assertEquals(4 * 700L, rests)
  }

  @Test
  fun `a scrub takes the handle where it is and follows the path to its end`() = runTest {
    val handle = object : ScrubHandle {
      override val x = 990f
      override val y = 300f
      override val top = 200f
      override val bottom = 1200f
    }
    gestures.scrub(handle, 1000) { it }
    val grab = touches.last { it.action == TouchAction.Down }
    assertEquals(Point(990f, 300f), grab.points.single())
    assertEquals(Point(990f, 1200f), touches.last().points.single())
    // It leaves the handle gradually: a jump would be the test's own gap.
    val first = touches.drop(touches.indexOf(grab) + 1).first { it.action == TouchAction.Move }
    assertTrue(abs(first.points[0].y - 300f) < 60f)
  }

  @Test
  fun `the scrub paths stay on the track`() {
    for (path in listOf(ScrubPath.sweep, ScrubPath.shake, ScrubPath.steps)) {
      for (k in 0..1000) assertTrue(path(k / 1000f) in 0f..1f)
    }
    assertEquals(0f, ScrubPath.sweep(0f), 0f)
    assertEquals(1f, ScrubPath.sweep(1f), 0f)
    assertEquals(8, (0..999).map { ScrubPath.steps(it / 1000f) }.distinct().size)
    val turns = (1..999).count { k ->
      val (a, b, c) = listOf(k - 1, k, k + 1).map { ScrubPath.shake(it / 1000f) }
      (b - a) * (c - b) < 0
    }
    assertEquals("shakes", 6, turns)
  }

  @Test
  fun `a tap is short, a long press is held past the timeout before it moves`() = runTest {
    gestures.tap(Point(10f, 20f))
    assertEquals(listOf(TouchAction.Down, TouchAction.Up), actions())
    assertTrue(rests in 1..200)
    touches.clear()
    rests = 0
    gestures.longPressDrag(Point(10f, 10f), Point(10f, 500f), 160)
    assertTrue(rests > 400)
    assertEquals(TouchAction.Down, actions().first())
    assertEquals(Point(10f, 500f), touches.last().points.single())
  }

  @Test
  fun `back starts, progresses to the end, and commits or cancels`() = runTest {
    gestures.back(commit = true, ms = 80)
    assertEquals(Back.Started::class, backs.first()::class)
    val progress = backs.filterIsInstance<Back.Progressed>().map { it.progress }
    assertEquals(progress.sorted(), progress)
    assertEquals(1f, progress.last(), 0f)
    assertEquals(Back.Committed, backs.last())
    backs.clear()
    gestures.back(commit = false, ms = 80)
    assertEquals(Back.Cancelled, backs.last())
  }
}
