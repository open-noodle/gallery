package de.opennoodle.gallery.feature.widget

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.cleanup.CleanupCalendar
import de.opennoodle.gallery.core.rest.cleanup.CleanupFilters
import de.opennoodle.gallery.core.rest.cleanup.CleanupHub
import de.opennoodle.gallery.core.rest.cleanup.CleanupPhoto
import de.opennoodle.gallery.core.rest.cleanup.CleanupQueue
import de.opennoodle.gallery.core.rest.cleanup.CleanupSeries
import de.opennoodle.gallery.core.rest.cleanup.CleanupServer
import de.opennoodle.gallery.core.rest.cleanup.CommitResult
import de.opennoodle.gallery.core.rest.cleanup.MarksStore
import de.opennoodle.gallery.core.rest.cleanup.PhotoDetails
import de.opennoodle.gallery.core.rest.cleanup.QueueCount
import de.opennoodle.gallery.core.rest.cleanup.QueuePage
import de.opennoodle.gallery.core.rest.cleanup.ResolveGroup
import de.opennoodle.gallery.core.rest.cleanup.RewindYear
import de.opennoodle.gallery.core.rest.cleanup.ServerKind
import de.opennoodle.gallery.core.rest.cleanup.TrashLookup
import de.opennoodle.gallery.core.rest.cleanup.TrashTotal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Collections

/** A cleanup photo of the server's, as a queue's first. */
internal fun cleanupPhoto(n: Int, video: Boolean = false) =
  CleanupPhoto(id(n), video, "IMG_$n.jpg", "2020-08-15T10:00:00.000Z", 4000, 3000, null, 1000, false, false, null, false)

/** The Cleanup calls as a test answers them; [asked] what was asked, in order. */
internal class FakeCleanup : CleanupServer {
  val asked: MutableList<String> = Collections.synchronizedList(ArrayList())
  val counts = HashMap<CleanupQueue, QueueCount>()
  val refused = HashMap<CleanupQueue, AppError>()
  val firsts = HashMap<CleanupQueue, CleanupPhoto>()
  var calendarError: AppError? = null

  override suspend fun calendar(): CleanupCalendar {
    asked += "calendar"
    calendarError?.let { throw AppException(it) }
    return CleanupCalendar(emptyList(), 0, 0)
  }

  override suspend fun count(queue: CleanupQueue, filters: CleanupFilters?): QueueCount {
    asked += "count ${queue.wire}" + if (filters == null) "" else " filtered"
    refused[queue]?.let { throw AppException(it) }
    return counts[queue] ?: QueueCount(0, 0)
  }

  override suspend fun page(queue: CleanupQueue, cursor: String?, limit: Int, filters: CleanupFilters?): QueuePage {
    asked += "page ${queue.wire} $limit" + if (filters == null) "" else " filtered"
    return QueuePage(listOfNotNull(firsts[queue]), emptyList(), null)
  }

  override suspend fun rewindYears(monthDay: Int): List<RewindYear> = error("not asked")
  override suspend fun rewindPhotos(monthDay: Int, year: Int): List<CleanupPhoto> = error("not asked")
  override suspend fun trash(): TrashTotal = error("not asked")
  override suspend fun commit(queue: CleanupQueue, trash: List<RemoteId>, favorite: List<RemoteId>, keep: List<RemoteId>, completeMonthDay: Int?): CommitResult = error("not asked")
  override suspend fun lookup(ids: List<RemoteId>): TrashLookup = error("not asked")
  override suspend fun duplicates(): List<CleanupSeries> = error("not asked")
  override suspend fun resolve(groups: List<ResolveGroup>): Set<RemoteId> = error("not asked")
  override suspend fun dismiss(group: RemoteId) = error("not asked")
  override suspend fun details(id: RemoteId): PhotoDetails = error("not asked")
  override suspend fun albumsOf(id: RemoteId): List<String> = error("not asked")
}

/** The Cleanup overview's figures as the background run fetches them for the widget, with the calls the overview makes. */
class CleanupFetchTest {
  @get:Rule val temporary = TemporaryFolder()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
  private val server = FakeCleanup()
  private var kind = ServerKind.Gallery

  private fun hub() = CleanupHub(scope, server, MarksStore({ temporary.root }), id(1001), { kind }, { true })

  @After
  fun stop() = scope.cancel()

  private fun fetch(hub: CleanupHub = hub()) = blocking { CleanupFetch.of(hub, NOW) }

  @Test
  fun `each quick win's count, the total of those that answered, and the first photo of the three largest that the overview covers`() {
    server.counts += mapOf(
      CleanupQueue.SpaceHogs to QueueCount(6, 1_288_490_189), CleanupQueue.Bursts to QueueCount(14, 157_286_400),
      CleanupQueue.Screenshots to QueueCount(52, 83_886_080, 40.0), CleanupQueue.Duplicates to QueueCount(12, 314_572_800),
      CleanupQueue.Blurry to QueueCount(38, 104_857_600),
    )
    server.firsts += mapOf(CleanupQueue.SpaceHogs to cleanupPhoto(70, video = true), CleanupQueue.Screenshots to cleanupPhoto(71), CleanupQueue.Blurry to cleanupPhoto(72))
    assertEquals(
      ShelfCleanup(
        NOW, 1_949_093_069,
        listOf(
          ShelfCleanupQueue("space_hogs", 6, 1_288_490_189, picture = ShelfWriter.fileOf(id(70)), photo = id(70)),
          ShelfCleanupQueue("bursts", 14, 157_286_400),
          ShelfCleanupQueue("screenshots", 52, 83_886_080, analysing = true),
          ShelfCleanupQueue("duplicates", 12, 314_572_800),
          ShelfCleanupQueue("blurry", 38, 104_857_600),
        ),
      ),
      fetch(),
    )
    // Space hogs, duplicates and bursts are shown: of them only Space hogs has a cover on the overview. No filters, as the overview asks.
    assertEquals(
      listOf("calendar", "count space_hogs", "count bursts", "count screenshots", "count duplicates", "count blurry", "page space_hogs 1"),
      server.asked,
    )
  }

  @Test
  fun `a queue refused is left out, one that failed too, and the total is of those that answered`() {
    server.counts += mapOf(CleanupQueue.Screenshots to QueueCount(9, 20), CleanupQueue.Blurry to QueueCount(3, 5))
    server.refused += mapOf(CleanupQueue.Duplicates to AppError.Forbidden, CleanupQueue.Bursts to AppError.Unreachable)
    server.firsts += mapOf(CleanupQueue.Screenshots to cleanupPhoto(71), CleanupQueue.Blurry to cleanupPhoto(72))
    val read = fetch()!!
    assertEquals(listOf("space_hogs", "screenshots", "blurry"), read.queues.map { it.id })
    assertEquals(25L, read.bytes)
    assertEquals(listOf(null, ShelfWriter.fileOf(id(71)), ShelfWriter.fileOf(id(72))), read.queues.map { it.picture })
    assertEquals(listOf(null, id(71), id(72)), read.queues.map { it.photo })
    assertEquals("no cover for an empty queue", listOf("page screenshots 1", "page blurry 1"), server.asked.filter { it.startsWith("page") })
  }

  @Test
  fun `a server without cleanup says so, and nothing more is asked`() {
    kind = ServerKind.Stock
    assertEquals(ShelfCleanup(NOW, supported = false), fetch())
    assertEquals(emptyList<String>(), server.asked)
    kind = ServerKind.Gallery
    server.calendarError = AppError.Unsupported
    assertEquals(ShelfCleanup(NOW, supported = false), fetch())
  }

  @Test
  fun `a server that does not answer, or whose kind is not known yet, gives nothing, so what was fetched before stays`() {
    server.calendarError = AppError.Unreachable
    assertNull(fetch())
    assertEquals(listOf("calendar"), server.asked)
    server.calendarError = null
    server.refused += CleanupQueue.quickWins.associateWith { AppError.Unreachable }
    assertNull("no queue answered", fetch())
    kind = ServerKind.Unknown
    assertNull(fetch())
  }

  private companion object {
    const val NOW = 1_797_332_400_000L
  }
}
