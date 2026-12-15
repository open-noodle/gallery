package de.opennoodle.gallery.feature.widget

import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import kotlin.random.Random

class TimelinePhotosTest {
  private val timelines = FakeTimelines()
  private val photos = TimelinePhotos(timelines, Random(1))

  private fun random(choice: PhotoChoice, count: Int = 100) = blocking { photos.random(choice, count).map { it.ref.row.low.toInt() } }

  @Test
  fun `each choice has its photos`() {
    timelines.put(TimelineScope.Main(), listOf(photo(1), photo(2)))
    timelines.put(TimelineScope.Favorites, listOf(photo(3)))
    timelines.put(TimelineScope.Album(id(9)), listOf(photo(4)))
    assertEquals(listOf(1, 2), random(PhotoChoice.All).sorted())
    assertEquals(listOf(3), random(PhotoChoice.Favorites))
    assertEquals(listOf(4), random(PhotoChoice.Album(id(9))))
    assertEquals("one that is not here", emptyList<Int>(), random(PhotoChoice.Album(id(8))))
    assertEquals("closed", 3, timelines.closed.size)
  }

  @Test
  fun `only still photos of the server's, and nothing that is locked or trashed whatever the timeline says`() {
    timelines.put(
      TimelineScope.Main(),
      listOf(
        photo(1), photo(2, AssetKind.Video), photo(3, onServer = false), photo(4, AssetKind.Other), photo(5, visibility = AssetVisibility.Locked),
        photo(6, visibility = AssetVisibility.Hidden), photo(7, visibility = null), photo(8, deletedAt = 5), photo(9, visibility = AssetVisibility.Archive),
      ),
    )
    assertEquals(listOf(1, 9), random(PhotoChoice.All).sorted())
  }

  @Test
  fun `every photo is as likely, however many there are`() {
    timelines.put(TimelineScope.Main(), List(50) { photo(it + 1) })
    val seen = IntArray(51)
    repeat(2_000) { random(PhotoChoice.All, 5).also { some -> assertEquals(5, some.toSet().size) }.forEach { seen[it]++ } }
    // 200 each, if it is.
    for (n in 1..50) assertTrue("$n: ${seen[n]}", seen[n] in 140..270)
    val firsts = IntArray(51)
    repeat(2_000) { firsts[random(PhotoChoice.All, 5).first()]++ }
    for (n in 1..50) assertTrue("$n first: ${firsts[n]}", firsts[n] in 15..75)
  }

  @Test
  fun `the few photos among many videos are found`() {
    timelines.put(TimelineScope.Main(), List(200) { photo(it + 2, AssetKind.Video) } + photo(1))
    assertEquals(listOf(1), random(PhotoChoice.All, 5))
  }

  @Test
  fun `of those that are named, what is here and may be shown, videos too`() {
    val named = listOf(1, 2, 3).map(::id)
    timelines.put(TimelineScope.RemoteAssets(named), listOf(photo(1, AssetKind.Video), photo(3, visibility = AssetVisibility.Locked)))
    assertEquals(listOf(id(1)), blocking { photos.among(named) }.map { it.ref.remote })
    assertEquals(emptyList<Any>(), blocking { photos.among(emptyList()) })
  }

  @Test
  fun `a timeline that cannot be read is a failure, not an empty one`() {
    timelines.scopes[TimelineScope.Main()] = MutableStateFlow(TimelineState.Failed(IOException("disk")))
    try {
      random(PhotoChoice.All)
      fail()
    } catch (_: IOException) {
    }
    assertEquals(listOf<TimelineScope>(TimelineScope.Main()), timelines.closed)
  }

  private fun newest(choice: PhotoChoice, count: Int = 9) = blocking { photos.newest(choice, count).map { it.ref.row.low.toInt() } }

  @Test
  fun `a collection's newest added first, still photos of the server's that may be shown, among its most recently taken`() {
    // The index is newest taken first: 1 was taken last.
    val taken = (1..250).map { photo(it, uploadedAt = if (it == 240) 9_999 else 1_000L - it) }
    timelines.put(TimelineScope.Space(id(9)), listOf(photo(300, AssetKind.Video, uploadedAt = 50_000), photo(301, visibility = AssetVisibility.Locked, uploadedAt = 50_000)) + taken)
    assertEquals("by upload; one taken long ago is past what one look reads", (1..9).toList(), newest(PhotoChoice.Space(id(9))))
    timelines.put(TimelineScope.Album(id(8)), listOf(photo(5, uploadedAt = 1), photo(6, uploadedAt = 3), photo(7, uploadedAt = 2)))
    assertEquals(listOf(6, 7), newest(PhotoChoice.Album(id(8)), 2))
  }
}
