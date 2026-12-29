package de.opennoodle.gallery.core.rest.cleanup

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId

internal fun rid(n: Int) = RemoteId(7, n.toLong())

internal fun photo(n: Int, year: Int = 2020, kept: Boolean = false, size: Long = 1000, city: String? = null) =
  CleanupPhoto(rid(n), false, "p$n.jpg", "$year-08-15T10:00:00.000Z", 4000, 3000, null, size, false, false, city, kept)

/** A server that answers as a test says, and remembers what it was asked. */
internal class FakeCleanupServer : CleanupServer {
  val calls = mutableListOf<String>()
  val commits = mutableListOf<List<Any?>>()
  var calendarAnswer: () -> CleanupCalendar = { CleanupCalendar(emptyList(), 0, 0) }
  var years: List<RewindYear> = emptyList()
  var photos: Map<Int, List<CleanupPhoto>> = emptyMap()
  var pages: List<QueuePage> = emptyList()
  var pageFails: Set<Int> = emptySet()
  var failCommitAt: Int? = null
  var skippedIds: Set<RemoteId> = emptySet()
  var inSpaces: Set<RemoteId> = emptySet()
  var external: Set<RemoteId> = emptySet()
  var lookupFails = false
  var countAnswer: (CleanupQueue) -> QueueCount = { QueueCount(0, 0) }
  var duplicateGroups: List<CleanupSeries> = emptyList()
  val lookups = mutableListOf<List<RemoteId>>()

  override suspend fun calendar(): CleanupCalendar {
    calls += "calendar"
    return calendarAnswer()
  }

  override suspend fun rewindYears(monthDay: Int): List<RewindYear> {
    calls += "years $monthDay"
    return years
  }

  override suspend fun rewindPhotos(monthDay: Int, year: Int): List<CleanupPhoto> {
    calls += "photos $monthDay/$year"
    return photos[year].orEmpty()
  }

  override suspend fun page(queue: CleanupQueue, cursor: String?, limit: Int, filters: CleanupFilters?): QueuePage {
    val index = cursor?.toInt() ?: 0
    calls += "page ${queue.wire} ${cursor ?: "-"} $limit ${filters?.query(queue)?.joinToString(",") { "${it.first}=${it.second}" } ?: "none"}"
    if (index in pageFails) throw AppException(AppError.Unreachable)
    return pages.getOrElse(index) { QueuePage(emptyList(), emptyList(), null) }
  }

  override suspend fun count(queue: CleanupQueue, filters: CleanupFilters?): QueueCount {
    calls += "count ${queue.wire}"
    return countAnswer(queue)
  }

  override suspend fun trash(): TrashTotal {
    calls += "trash"
    return TrashTotal(0, 0)
  }

  override suspend fun commit(queue: CleanupQueue, trash: List<RemoteId>, favorite: List<RemoteId>, keep: List<RemoteId>, completeMonthDay: Int?): CommitResult {
    calls += "commit"
    if (failCommitAt == commits.size) throw AppException(AppError.Unreachable)
    commits += listOf(queue, trash, favorite, keep, completeMonthDay)
    val skipped = (trash + favorite + keep).filter { it in skippedIds }
    return CommitResult(trash.filter { it !in skippedIds }, favorite.size, keep.size + favorite.size, skipped.map { Skipped(it, "not_found") })
  }

  override suspend fun lookup(ids: List<RemoteId>): TrashLookup {
    calls += "lookup"
    if (lookupFails) throw AppException(AppError.Unreachable)
    val found = ids.chunked(CleanupServer.MAX_IDS).map { chunk ->
      lookups += chunk
      TrashLookup(chunk.filter { it in inSpaces }.toSet(), chunk.filter { it in external }.toSet())
    }
    return TrashLookup(found.flatMap { it.inSpaces }.toSet(), found.flatMap { it.external }.toSet())
  }

  override suspend fun duplicates(): List<CleanupSeries> {
    calls += "duplicates"
    if (duplicatesFail) throw AppException(AppError.Unreachable)
    return duplicateGroups.filter { it.id !in finished }
  }

  /** Groups the server is done with: it lists them no more, and refuses a whole request that names one, as servers before `not_found` do. */
  val finished = mutableSetOf<RemoteId>()

  /** The answer to the next request is lost, after the server finished these of its groups. */
  var losesAnswerAfter: Int? = null
  var duplicatesFail = false

  val resolved = mutableListOf<List<ResolveGroup>>()
  val dismissed = mutableListOf<RemoteId>()

  override suspend fun resolve(groups: List<ResolveGroup>): Set<RemoteId> {
    calls += "resolve"
    resolved += groups
    if (groups.any { it.id in finished }) throw AppException(AppError.Validation("Not found or no duplicate.delete access"))
    losesAnswerAfter?.let { count ->
      losesAnswerAfter = null
      finished += groups.take(count).map { it.id }
      throw AppException(AppError.Unreachable)
    }
    finished += groups.map { it.id }
    return groups.map { it.id }.toSet()
  }

  override suspend fun dismiss(group: RemoteId) {
    calls += "dismiss"
    dismissed += group
  }

  override suspend fun details(id: RemoteId) = PhotoDetails()

  override suspend fun albumsOf(id: RemoteId) = emptyList<String>()
}

internal class FakeActions : CleanupActions {
  val restored = mutableListOf<List<RemoteId>>()
  val stacked = mutableListOf<List<RemoteId>>()
  var changes = 0

  override suspend fun restore(ids: List<RemoteId>): AppError? {
    restored += ids
    return null
  }

  override suspend fun stack(ids: List<RemoteId>): AppError? {
    stacked += ids
    return null
  }

  override fun changed() {
    changes++
  }
}
