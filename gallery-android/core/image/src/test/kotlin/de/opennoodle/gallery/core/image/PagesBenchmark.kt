package de.opennoodle.gallery.core.image

import de.opennoodle.gallery.bench.pure.PureBenchmark
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.Test

/** What a frame and a new index cost the main thread, beside the drawing. */
class PagesBenchmark {
  private val graphics = FakeGraphics()
  private val geometry = PageGeometry(1, 20, 50f, 4f)
  private val index = index(List(200_000) { it + 1L })

  private fun pages() = Pages(
    CoroutineScope(Job()), graphics, { emptyList() }, { _, _, _ -> throw ImageError.Missing() }, Squares(graphics), Dispatchers.Default, { 0 }, workers = 0,
  ) { }

  @Test
  fun `a thousand frames of 24 pages`() {
    val pages = pages()
    val slots = geometry.slotsPerPage
    val list = List(24) { pages.get(geometry, index, it * slots, (it + 1) * slots) }
    PureBenchmark().assertWithin("1,000 frames", 50.0) {
      repeat(1_000) {
        for (i in 0 until 24) pages.refresh(pages.get(geometry, index, i * slots, (i + 1) * slots), 0)
        pages.want(list, 16, false, Long.MAX_VALUE)
      }
    }
  }

  @Test
  fun `24 pages found again in a new index`() {
    val pages = pages()
    val slots = geometry.slotsPerPage
    PureBenchmark().assertWithin("24 pages", 20.0) {
      pages.indexChanged()
      for (i in 0 until 24) pages.get(geometry, index, i * slots, (i + 1) * slots)
    }
  }

  @Test
  fun `a thumbhash`() {
    val hash = Base64Text.decode("1QcSHQRnh493V4dIh4eXh1h4kJUI")!!
    PureBenchmark().assertWithin("100 hashes", 40.0) { repeat(100) { decodeThumbHash(hash, 16) } }
  }
}
