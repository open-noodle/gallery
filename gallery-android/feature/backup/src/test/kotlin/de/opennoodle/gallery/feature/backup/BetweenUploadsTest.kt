package de.opennoodle.gallery.feature.backup

import de.opennoodle.gallery.core.backup.BackupStatus
import de.opennoodle.gallery.core.backup.GlobalReason
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Between two uploads the page keeps the last ones for a moment while more can go, so nothing below them moves (issue 1419;
 * iOS `BetweenUploadsTests.swift`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BetweenUploadsTest {
  private fun status(uploads: Int, ready: Int = 0, reason: GlobalReason? = null) =
    BackupStatus(reason, null, null, totals(ready = ready), false, uploading(uploads), null, emptySet())

  @Test
  fun `the last uploads stay while the next is being picked`() {
    val b = BetweenUploads()
    val first = status(1, ready = 3)
    b.show(first, 0)
    val (held, at) = b.show(status(0, ready = 2), 1_000)
    assertEquals(first.uploading, held?.uploading)
    assertEquals(1_000 + BetweenUploads.HOLD, at)
    assertEquals(2, b.show(status(2, ready = 1), 1_500).first?.uploading?.size)
  }

  @Test
  fun `the hold ends`() {
    val b = BetweenUploads()
    b.show(status(1, ready = 3), 0)
    b.show(status(0, ready = 2), 1_000)
    assertEquals(1, b.show(status(0, ready = 2), 2_000).first?.uploading?.size)
    val (after, at) = b.show(status(0, ready = 2), 1_000 + BetweenUploads.HOLD)
    assertEquals(0, after?.uploading?.size)
    assertNull(at)
  }

  @Test
  fun `nothing is held when nothing more can go`() {
    val b = BetweenUploads()
    b.show(status(1, ready = 1), 0)
    assertEquals(0, b.show(status(0), 100).first?.uploading?.size)
    b.show(status(1, ready = 3), 200)
    assertEquals(0, b.show(status(0, ready = 2, reason = GlobalReason.entries.first()), 300).first?.uploading?.size)
  }

  @Test
  fun `the flow shows the empty list once the hold is over, or the next upload at once`() = runTest {
    val statuses = MutableSharedFlow<BackupStatus?>()
    val seen = mutableListOf<Int?>()
    val collecting = launch { statuses.steadyBetweenUploads { testScheduler.currentTime }.collect { seen += it?.uploading?.size } }
    runCurrent()
    statuses.emit(status(1, ready = 3))
    statuses.emit(status(0, ready = 2))
    runCurrent()
    assertEquals(listOf(1, 1), seen)
    advanceTimeBy(BetweenUploads.HOLD - 1)
    assertEquals(listOf(1, 1), seen)
    advanceTimeBy(2)
    assertEquals(listOf(1, 1, 0), seen)
    statuses.emit(status(1, ready = 2))
    statuses.emit(status(0, ready = 1))
    advanceTimeBy(500)
    statuses.emit(status(1, ready = 1))
    advanceTimeBy(BetweenUploads.HOLD * 2)
    assertEquals(listOf(1, 1, 0, 1, 1, 1), seen)
    collecting.cancel()
  }
}
