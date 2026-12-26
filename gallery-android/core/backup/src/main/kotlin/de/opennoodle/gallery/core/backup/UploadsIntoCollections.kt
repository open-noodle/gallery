package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.BackupFacts
import de.opennoodle.gallery.core.api.CollectionTarget
import de.opennoodle.gallery.core.api.CollectionUploads
import de.opennoodle.gallery.core.api.PendingUpload
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.TaskId
import de.opennoodle.gallery.core.api.TaskKind
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * Photos of this phone on their way into an album or a space: manual requests with a destination. The journal keeps both, so they
 * are added there though the app is closed in between.
 */
class UploadsIntoCollections(private val engine: BackupEngine, private val facts: BackupFacts, private val sessions: SessionPort) : CollectionUploads {
  private val SessionState.account: AccountKey? get() = (this as? SessionState.Active)?.session?.account

  override suspend fun request(files: Collection<DeviceKey>, into: CollectionTarget): Set<DeviceKey> {
    if (sessions.state.value.account == null) return emptySet()
    val here = files.filterTo(LinkedHashSet()) { facts.find(it) != null }
    if (here.isNotEmpty()) engine.request(here, listOf(into.destination))
    return here
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  override fun pending(into: CollectionTarget): Flow<List<PendingUpload>> = sessions.state.map { it.account }.distinctUntilChanged().flatMapLatest { account ->
    if (account == null) flowOf(emptyList()) else {
      combine(engine.journal.changes.map { waiting(account, into) }.distinctUntilChanged(), engine.uploading) { requests, uploading ->
        requests.map { request ->
          val sending = uploading[request.source]
          PendingUpload(
            (request.source as Source.Device).key, request.name, if (sending == null || sending.size <= 0) 0.0 else (sending.sent.toDouble() / sending.size).coerceIn(0.0, 1.0),
            if (request.failed) error(request) else null,
          )
        }
      }
    }
  }

  override suspend fun retry(into: CollectionTarget) {
    request(failed(into).map { (it.source as Source.Device).key }, into)
  }

  override suspend fun dismissFailed(into: CollectionTarget) = engine.cancel(failed(into).map { TaskId(TaskKind.Upload, "${it.id}") })

  private suspend fun failed(into: CollectionTarget) = sessions.state.value.account?.let { waiting(it, into) }.orEmpty().filter { it.failed }

  private suspend fun waiting(account: AccountKey, into: CollectionTarget) =
    engine.journal.manual(account).filter { it.source is Source.Device && into.destination in it.destinations }

  private fun error(request: ManualRequest): AppError = when (request.error) {
    AttemptError.Gone -> AppError.Gone
    AttemptError.TooLarge, AttemptError.Rejected -> AppError.Validation(request.detail)
    AttemptError.Changed, AttemptError.Unreadable, AttemptError.Failed, null -> AppError.Unreachable
  }
}

/** A space album is an album as far as adding goes. */
internal val CollectionTarget.destination: Destination
  get() = when (this) {
    is CollectionTarget.Album -> Destination.Album(album)
    is CollectionTarget.SpaceAlbum -> Destination.Album(album)
    is CollectionTarget.Space -> Destination.Space(space)
  }
