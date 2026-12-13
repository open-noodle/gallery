package de.opennoodle.gallery.feature.viewer

import de.opennoodle.gallery.core.api.SlideshowOrder
import de.opennoodle.gallery.core.api.TimelineScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `slideshow_controller_test.dart` and the delegate part of `slideshow_page_test.dart`, on the clock alone. */
class SlideshowTest {
  private val slide = 3_000L
  private val tick = 10L

  /** A screen that shows what it is told at once, and says what happened. */
  private class Show(var nextIndex: (Int) -> Int? = { it + 1 }) : SlideHost {
    val events = ArrayList<String>()
    val videos = HashMap<Int, Long>()
    val ended = HashSet<Int>()
    lateinit var clock: SlideClock
    override fun nextAfter(index: Int) = nextIndex(index)
    override fun videoPosition(index: Int) = videos[index]
    override fun isVideoEnded(index: Int) = index in ended
    override fun playing(index: Int, on: Boolean) {
      events += if (on) "play" else "pause"
    }

    override fun show(index: Int, from: Int) {
      events += "show $index"
      clock.shown(index)
    }
  }

  private fun show(nextIndex: (Int) -> Int? = { it + 1 }, videos: Map<Int, Long> = emptyMap()): Show =
    Show(nextIndex).apply {
      this.videos += videos
      clock = SlideClock(slide, 0, this)
      clock.begin()
    }

  @Test
  fun `it moves on once the slide's time has passed`() {
    val show = show()
    show.clock.tick(slide - tick)
    assertEquals(listOf("show 0"), show.events)
    show.clock.tick(tick * 2)
    assertEquals(listOf("show 0", "show 1"), show.events)
  }

  @Test
  fun `it shows the slide the order says comes next`() {
    val show = show({ 7 })
    show.clock.tick(slide + tick)
    assertEquals(listOf("show 0", "show 7"), show.events)
  }

  @Test
  fun `it stops where nothing follows`() {
    val show = show({ null })
    show.clock.tick(slide + tick)
    assertEquals(listOf("show 0"), show.events)
    assertTrue(show.clock.paused)
    assertTrue(show.clock.ended)
  }

  @Test
  fun `paused, its time stands still`() {
    val show = show()
    show.clock.pause()
    assertEquals(listOf("show 0", "pause"), show.events)
    show.clock.tick(slide * 2)
    assertEquals(listOf("show 0", "pause"), show.events)
  }

  @Test
  fun `resumed, the slide goes on from where it was`() {
    val show = show()
    show.clock.tick(slide * 3 / 4)
    show.clock.pause()
    show.clock.resume()
    show.clock.tick(slide / 4 - tick)
    assertEquals(listOf("show 0", "pause", "play"), show.events)
    show.clock.tick(tick * 2)
    assertEquals(listOf("show 0", "pause", "play", "show 1"), show.events)
  }

  @Test
  fun `a video that plays on is not cut off by the slide's time`() {
    val show = show(videos = mapOf(0 to 0L))
    for (i in 1..3) {
      show.videos[0] = slide * i
      show.clock.tick(slide + tick)
    }
    assertEquals(listOf("show 0"), show.events)
  }

  @Test
  fun `a video that stalls is left once the slide's time passes`() {
    val show = show(videos = mapOf(0 to 0L))
    show.clock.tick(slide - tick)
    assertEquals(listOf("show 0"), show.events)
    show.clock.tick(tick * 2)
    assertEquals(listOf("show 0", "show 1"), show.events)
  }

  @Test
  fun `a video that ends moves on at once`() {
    val show = show(videos = mapOf(0 to 0L))
    show.clock.videoEnded()
    assertEquals(listOf("show 0", "show 1"), show.events)
  }

  @Test
  fun `a video that ends while paused does not move on`() {
    val show = show(videos = mapOf(0 to 0L))
    show.clock.pause()
    show.clock.videoEnded()
    assertEquals(listOf("show 0", "pause"), show.events)
  }

  @Test
  fun `resuming on a video that ended moves on`() {
    val show = show(videos = mapOf(0 to 0L))
    show.clock.pause()
    show.ended += 0
    show.clock.resume()
    assertEquals(listOf("show 0", "pause", "show 1"), show.events)
  }

  @Test
  fun `a slide the user swiped to gets its whole time`() {
    val show = show()
    show.clock.tick(slide * 6 / 10)
    show.clock.shown(2)
    assertEquals(0f, show.clock.progress)
    show.clock.tick(slide - tick)
    assertEquals(listOf("show 0"), show.events)
    show.clock.tick(tick * 2)
    assertEquals(listOf("show 0", "show 3"), show.events)
  }

  @Test
  fun `a new order is asked again`() {
    val show = show()
    assertEquals(1, show.clock.next)
    show.nextIndex = { 7 }
    show.clock.recalculate()
    assertEquals(7, show.clock.next)
  }

  @Test
  fun `each slide zooms the other way, and not at all with reduced motion`() {
    val show = show()
    val first = show.clock.zoomOut
    assertEquals(1f, slideZoom(0f, first, reduced = false), .001f)
    assertEquals(1.05f, slideZoom(.5f, first, reduced = false), .001f)
    show.clock.tick(slide + tick)
    assertNotEquals(first, show.clock.zoomOut)
    assertEquals(SLIDE_ZOOM, slideZoom(0f, show.clock.zoomOut, reduced = false), .001f)
    assertEquals(1.07f, slideZoom(.3f, show.clock.zoomOut, reduced = false), .001f)
    assertEquals(1f, slideZoom(.5f, show.clock.zoomOut, reduced = true), .001f)
  }

  @Test
  fun `a new time per slide goes on from the same share`() {
    val show = show()
    show.clock.tick(slide / 2)
    show.clock.slideMs = slide * 2
    show.clock.tick(slide - tick)
    assertEquals(listOf("show 0"), show.events)
    show.clock.tick(tick * 2)
    assertEquals(listOf("show 0", "show 1"), show.events)
  }

  // ---- the order (`slideshow_page_test.dart`, delegate API)

  @Test
  fun `forward wraps past the end`() {
    val order = SlideOrder(SlideshowOrder.Forward, repeat = true, seed = 1)
    assertEquals(1, order.next(0, 3))
    assertEquals(0, order.next(2, 3))
  }

  @Test
  fun `backward wraps past the start`() {
    val order = SlideOrder(SlideshowOrder.Backward, repeat = true, seed = 1)
    assertEquals(1, order.next(2, 3))
    assertEquals(2, order.next(0, 3))
  }

  @Test
  fun `without repeat it ends at the last, or at the first going backward`() {
    assertEquals(2, SlideOrder(SlideshowOrder.Forward, false, 1).next(1, 3))
    assertNull(SlideOrder(SlideshowOrder.Forward, false, 1).next(2, 3))
    assertEquals(0, SlideOrder(SlideshowOrder.Backward, false, 1).next(1, 3))
    assertNull(SlideOrder(SlideshowOrder.Backward, false, 1).next(0, 3))
  }

  @Test
  fun `nothing to show ends it`() {
    assertNull(SlideOrder(SlideshowOrder.Forward, true, 1).next(0, 0))
    assertNull(SlideOrder(SlideshowOrder.Forward, true, 1).first(0, 0))
  }

  @Test
  fun `shuffle shows each once per round, then another round, never the same twice in a row`() {
    val order = SlideOrder(SlideshowOrder.Shuffle, repeat = true, seed = 42)
    val size = 20
    var at = order.first(5, size)!!
    val seen = mutableListOf(order.round to at)
    repeat(size * 3) {
      at = order.next(at, size)!!
      assertNotEquals("no slide twice in a row", seen.last().second, at)
      seen += order.round to at
    }
    val rounds = seen.groupBy({ it.first }, { it.second })
    // The first round begins where the user was; each later one holds every slide once, in an order of its own.
    val whole = rounds.filterKeys { it >= 1 }.values.filter { it.size == size }
    assertTrue(whole.size >= 2)
    for (round in whole) assertEquals(size, round.toSet().size)
    assertNotEquals("each round in another order", whole[0], whole[1])
  }

  @Test
  fun `asking again what follows the last of a shuffled round, as a changed list does, neither skips nor starts another round`() {
    val order = SlideOrder(SlideshowOrder.Shuffle, repeat = true, seed = 42)
    val size = 5
    var at = order.first(0, size)!!
    var next = order.next(at, size)!!
    while (order.round == 0) {
      at = next
      next = order.next(at, size)!!
    }
    // [at] ended the first round, [next] begins the second.
    assertEquals(1, order.round)
    assertEquals(next, order.next(at, size))
    assertEquals(next, order.next(at, size))
    assertEquals(1, order.round)
    // Then it goes on through the second round from its first slide.
    val second = mutableListOf(next)
    repeat(size - 1) { second += order.next(second.last(), size)!! }
    assertEquals(size, second.toSet().size)
    assertEquals(1, order.round)
  }

  @Test
  fun `a frame after a long while away counts as one frame, not as the whole while`() {
    assertEquals(16L, frameStep(last = 1_000, now = 1_016))
    assertEquals(64L, frameStep(last = 1_000, now = 61_000))
  }

  @Test
  fun `shuffle without repeat ends after one round, unlike Flutter's, which never ends`() {
    val order = SlideOrder(SlideshowOrder.Shuffle, repeat = false, seed = 7)
    val size = 6
    var at: Int? = order.first(0, size)
    var shown = 0
    val seen = HashSet<Int>()
    while (at != null && shown < 100) {
      seen += at
      shown++
      at = order.next(at, size)
    }
    assertTrue("it ends: $shown", shown <= size)
    assertTrue(seen.size == shown)
  }

  @Test
  fun `the same seed and round give the same order after process death`() {
    val one = SlideOrder(SlideshowOrder.Shuffle, true, 99)
    val two = SlideOrder(SlideshowOrder.Shuffle, true, 99)
    assertEquals((0 until 10).map { one.next(it, 10) }, (0 until 10).map { two.next(it, 10) })
  }

  @Test
  fun `skipped slides are passed over, and where all are skipped nothing is shown`() {
    val order = SlideOrder(SlideshowOrder.Forward, true, 1)
    val videos = setOf(1, 2)
    assertEquals(3, order.next(0, 5) { it in videos })
    assertEquals(0, order.first(0, 5) { it in videos })
    assertEquals(3, order.first(1, 5) { it in videos })
    assertNull(order.next(0, 3) { true })
    assertNull(order.first(0, 3) { true })
  }

  @Test
  fun `what is kept across process death is ids and the seed`() {
    val kept = OpenShow(TimelineScope.Album(id("album")), row(4), seed = 5, round = 2, paused = true)
    assertEquals(kept, OpenShow.restore(kept.save()))
    assertNull(OpenShow.restore("{nonsense"))
    assertFalse(kept.save().contains("IMG"))
  }
}
