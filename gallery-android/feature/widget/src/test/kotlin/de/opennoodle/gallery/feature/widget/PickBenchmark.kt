package de.opennoodle.gallery.feature.widget

import de.opennoodle.gallery.bench.pure.PureBenchmark
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.TileFlags
import org.junit.Test
import kotlin.random.Random

/** What a widget does every 20 minutes with a library of 200,000, beside reading its index. */
class PickBenchmark {
  private val index = IndexSnapshot(1, SIZE, null, LongArray(SIZE) { it.toLong() }, IntArray(SIZE), IntArray(SIZE), IntArray(SIZE) { TileFlags.ON_SERVER }, intArrayOf(0))
  private val photos = TimelinePhotos(FakeTimelines(), Random(1))

  @Test
  fun `24 of 200,000`() = PureBenchmark().assertWithin("24 of 200,000", 20.0) { photos.sample(index, 24) }

  private companion object {
    const val SIZE = 200_000
  }
}
