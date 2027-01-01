package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.AssetMutationsPort
import de.opennoodle.gallery.core.api.CheckedCopies
import de.opennoodle.gallery.core.api.CopyDeletion
import de.opennoodle.gallery.core.api.DeviceDeletion
import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.TaskKind
import de.opennoodle.gallery.core.api.TaskProgressStore
import de.opennoodle.gallery.core.api.TaskRun
import de.opennoodle.gallery.core.db.CoreDatabase
import de.opennoodle.gallery.core.db.Transaction
import de.opennoodle.gallery.core.db.belongsTo
import de.opennoodle.gallery.core.db.patchAlbumCover
import de.opennoodle.gallery.core.db.patchDateTime
import de.opennoodle.gallery.core.db.patchDeleted
import de.opennoodle.gallery.core.db.patchDescription
import de.opennoodle.gallery.core.db.patchFavorites
import de.opennoodle.gallery.core.db.patchLocation
import de.opennoodle.gallery.core.db.patchProfilePicture
import de.opennoodle.gallery.core.db.patchRating
import de.opennoodle.gallery.core.db.patchRemovedFromAlbum
import de.opennoodle.gallery.core.db.patchRestored
import de.opennoodle.gallery.core.db.patchStackCover
import de.opennoodle.gallery.core.db.patchStacked
import de.opennoodle.gallery.core.db.patchTrashed
import de.opennoodle.gallery.core.db.patchUnstacked
import de.opennoodle.gallery.core.db.patchVisibility
import de.opennoodle.gallery.core.db.trashOf
import de.opennoodle.gallery.core.http.ServerConnection
import de.opennoodle.gallery.core.http.sendFile
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.ZoneOffset

/**
 * Asks the server in steps and writes what it confirmed: at once for the screen, and so that a sync already under way cannot take
 * it back (`Patches.kt`). [scope] is the app's, so leaving a screen ends nothing. Nothing is kept for later: what the server
 * could not be asked failed.
 */
class AssetMutations(
  private val scope: CoroutineScope,
  private val sessions: SessionPort,
  private val connection: ServerConnection,
  private val db: CoreDatabase,
  private val capabilities: () -> Capabilities,
  private val tasks: TaskProgressStore = TaskProgressStore(),
  private val device: DeviceDeletion = DeviceDeletion.Off,
  /** The server has more to say about it, such as the names of a place. */
  private val onChanged: () -> Unit = {},
  private val log: (LogLevel, String, Throwable?) -> Unit = { _, _, _ -> },
  private val now: () -> Long = System::currentTimeMillis,
  private val step: Int = STEP,
) : AssetMutationsPort {
  private class Running(val mutation: Mutation, val job: Job)

  private val lock = Any()
  private val running = ArrayList<Running>()

  // Room for many, so that nobody who listens holds a change up.
  private val _favorites = MutableSharedFlow<Mutation.SetFavorite>(extraBufferCapacity = 64)
  override val favorites: Flow<Mutation.SetFavorite> = _favorites.asSharedFlow()

  override fun start(mutation: Mutation): Deferred<MutationResult> {
    // The session that asked, even if it is over by the time this runs.
    val session = (sessions.state.value as? SessionState.Active)?.session
    return synchronized(lock) {
      val before = running.filter { it.mutation.overlaps(mutation) }.map { it.job }
      val deferred = scope.async {
        before.forEach { it.join() }
        if (session == null) failed(mutation, AppError.Unauthorized) else perform(session, mutation)
      }
      val entry = Running(mutation, deferred)
      running += entry
      deferred.invokeOnCompletion { synchronized(lock) { running -= entry } }
      deferred
    }
  }

  private fun Mutation.overlaps(other: Mutation): Boolean {
    if (assets.isEmpty() || other.assets.isEmpty()) return true
    val (small, large) = if (assets.size < other.assets.size) assets to other.assets else other.assets to assets
    val mine = small.toSet()
    return large.any { it in mine }
  }

  private fun failed(mutation: Mutation, error: AppError) =
    MutationResult(emptyList(), mutation.assets.associateWith { error }, error = error)

  private suspend fun perform(session: Session, mutation: Mutation): MutationResult {
    val task = TaskRun.begin(tasks, TaskKind.Bulk, mutation.assets.size, "", mutation.verb)
    try {
      val result = Performing(session, MutationServer(connection.transport(session)) { Capability.ViewerFavorites in capabilities() }, task).run(mutation)
      result.error?.let { error ->
        if (error is AppError.Bug) log(LogLevel.Error, "${mutation.javaClass.simpleName} failed", error.cause)
        else log(LogLevel.Warning, "${mutation.javaClass.simpleName}: ${result.failed.size} of ${mutation.assets.size} failed, $error", null)
      }
      task.end(cancelled = result.declined)
      if (result.done.isNotEmpty() || result.isSuccess) onChanged()
      if (mutation is Mutation.SetFavorite && result.done.isNotEmpty()) _favorites.emit(Mutation.SetFavorite(result.done, mutation.favorite))
      return result
    } catch (e: CancellationException) {
      task.end(cancelled = true)
      throw e
    } catch (e: Exception) {
      log(LogLevel.Error, "${mutation.javaClass.simpleName} failed", e)
      task.failed(AppError.Bug(e), mutation.assets.size)
      task.end()
      return failed(mutation, AppError.Bug(e))
    }
  }

  private inner class Performing(private val session: Session, private val server: MutationServer, private val task: TaskRun) {
    private val done = ArrayList<RemoteId>()
    private val failed = LinkedHashMap<RemoteId, AppError>()
    private var count = 0
    private var error: AppError? = null

    suspend fun run(mutation: Mutation): MutationResult = when (mutation) {
      is Mutation.SetFavorite -> steps(mutation.assets, { server.setFavorites(it, mutation.favorite) }) { patchFavorites(it, mutation.favorite, now()) }
        .result()
      is Mutation.Archive -> visibility(mutation.assets, "archive").result { Mutation.Unarchive(it) }
      is Mutation.Unarchive -> visibility(mutation.assets, "timeline").result { Mutation.Archive(it) }
      is Mutation.Unlock -> visibility(mutation.assets, "timeline").result { Mutation.Lock(it) }
      is Mutation.Lock -> lock(mutation)
      is Mutation.Trash -> trash(mutation)
      is Mutation.Restore -> steps(mutation.assets, { server.restore(it) }) { patchRestored(it, now()) }.result { Mutation.Trash(it) }
      is Mutation.DeleteForever -> deleteForever(mutation)
      is Mutation.SetDescription -> steps(mutation.assets, { server.setDescription(mutation.asset, mutation.text) }) {
        patchDescription(mutation.asset, mutation.text, now())
      }.result()
      is Mutation.SetRating -> steps(mutation.assets, { server.setRating(mutation.asset, mutation.rating) }) {
        patchRating(mutation.asset, mutation.rating, now())
      }.result()
      is Mutation.SetDateTime -> {
        val instant = mutation.at.toInstant().toEpochMilli()
        val wall = mutation.at.toLocalDateTime().toInstant(ZoneOffset.UTC).toEpochMilli()
        val zone = "UTC" + mutation.at.offset.id.replace("Z", "+00:00")
        steps(mutation.assets, { server.setDateTime(it, mutation.at) }) { patchDateTime(it, instant, wall, zone, now()) }.result()
      }
      is Mutation.SetLocation -> steps(mutation.assets, { server.setLocation(it, mutation.latitude, mutation.longitude) }) {
        patchLocation(it, mutation.latitude, mutation.longitude, now())
      }.result()
      is Mutation.AddTags -> addTags(mutation)
      is Mutation.RemoveTag -> answered(mutation.assets, { server.untag(mutation.tag, it) }).result()
      is Mutation.Stack -> stack(mutation)
      is Mutation.Unstack -> whole(mutation.assets, { server.unstack(mutation.stacks) }) { patchUnstacked(mutation.stacks, now()) }.result()
      is Mutation.SetStackCover -> whole(mutation.assets, { server.setStackCover(mutation.stack, mutation.asset) }) {
        patchStackCover(mutation.stack, mutation.asset, now())
      }.result()
      is Mutation.SetAlbumCover -> whole(mutation.assets, { server.setAlbumCover(mutation.album, mutation.asset) }) {
        patchAlbumCover(mutation.album, mutation.asset, now())
      }.result()
      is Mutation.RemoveFromAlbum -> answered(mutation.assets, { server.removeFromAlbum(mutation.album, it) }) {
        patchRemovedFromAlbum(mutation.album, it, now())
      }.result()
      Mutation.EmptyTrash -> trashed({ server.emptyTrash() }) { patchDeleted(it, now()) }
      Mutation.RestoreTrash -> trashed({ server.restoreTrash() }) { patchRestored(it, now()) }
      is Mutation.RemoveDeviceCopies -> onDevice(mutation.copies) { device.remove(device.check(it)) }
      is Mutation.DeleteDeviceFiles -> onDevice(mutation.copies) { device.deleteEverywhere(it) }
    }

    private suspend fun visibility(assets: List<RemoteId>, visibility: String) =
      steps(assets, { server.setVisibility(it, visibility) }) { patchVisibility(it, visibility, now()) }

    private suspend fun trash(mutation: Mutation.Trash): MutationResult {
      var gone = 0
      if (device.isAllowed && mutation.deviceCopies.isNotEmpty()) {
        // Who declines the phone's question declines the whole; where the system failed, nothing is asked of the server either.
        val done = device.deleteEverywhere(mutation.deviceCopies)
        gone = done.deleted.size
        if (gone == 0) return MutationResult(emptyList(), declined = done.failure == null, deviceKept = mutation.deviceCopies.size, error = done.failure?.let { AppError.Bug(it) })
      }
      steps(mutation.assets, { server.delete(it, force = false) }) { patchTrashed(it, now()) }
      return result(gone, mutation.deviceCopies.size - gone) { Mutation.Restore(it) }
    }

    private suspend fun deleteForever(mutation: Mutation.DeleteForever): MutationResult {
      steps(mutation.assets, { server.delete(it, force = true) }) { patchDeleted(it, now()) }
      return withDevice(mutation.deviceCopies) { device.deleteEverywhere(it) }
    }

    /** Its bytes are on the server alone then, so it has to have them: asked while it still says so, before it is locked. */
    private suspend fun lock(mutation: Mutation.Lock): MutationResult {
      val checked = if (device.isAllowed && mutation.deviceCopies.isNotEmpty()) device.check(mutation.deviceCopies) else CheckedCopies()
      visibility(mutation.assets, "locked")
      // For good: the phone's trash would still show it.
      return withDevice(mutation.deviceCopies) { device.remove(checked, trash = false) }
    }

    /** The phone's copies go last, and only when the server did all that was asked. */
    private suspend fun withDevice(files: List<DeviceKey>, delete: suspend (List<DeviceKey>) -> CopyDeletion): MutationResult {
      val done = if (device.isAllowed && files.isNotEmpty() && failed.isEmpty()) delete(files) else null
      done?.failure?.let { error = error ?: AppError.Bug(it) }
      val gone = done?.deleted?.size ?: 0
      return result(gone, files.size - gone)
    }

    /** Files of this phone alone: nothing is asked of the server but, for copies, whether it has them. */
    private suspend fun onDevice(files: List<DeviceKey>, delete: suspend (List<DeviceKey>) -> CopyDeletion): MutationResult {
      if (!device.isAllowed) return MutationResult(emptyList(), deviceKept = files.size, error = AppError.Unsupported)
      val done = delete(files)
      return MutationResult(
        emptyList(), declined = done.declined, deviceDeleted = done.deleted.size, deviceKept = files.size - done.deleted.size,
        error = done.failure?.let { AppError.Bug(it) },
      )
    }

    private suspend fun addTags(mutation: Mutation.AddTags): MutationResult {
      val tags = mutation.tags.toMutableSet()
      if (mutation.created.isNotEmpty()) {
        val error = attempt { tags += server.createTags(mutation.created) }
        if (error != null) return fail(mutation.assets, error).result()
      }
      if (tags.isEmpty()) return result()
      answered(mutation.assets, { assets ->
        val (tagged, skipped) = server.tag(assets, tags)
        count += tagged
        skipped.associateWith { AppError.Forbidden }
      })
      return result(counted = count)
    }

    private suspend fun stack(mutation: Mutation.Stack): MutationResult {
      var made: MutationServer.Stacked? = null
      whole(mutation.assets, { made = server.stack(mutation.assets) }) {
        made?.let { patchStacked(it.id, session.account.userId, it.cover, it.members, now()) }
      }
      return result()
    }

    /** All of the trash: the server knows better what is in it. */
    private suspend fun trashed(ask: suspend () -> Int, patch: Transaction.(List<RemoteId>) -> Unit): MutationResult {
      var count = 0
      val error = attempt(patch = {
        val trash = trashOf(session.account.userId)
        patch(trash)
        done += trash
      }) { count = ask() }
      return MutationResult(if (error == null) done else emptyList(), count = count, error = error)
    }

    /** In steps, and of a step that is refused for the sake of one photo the rest. Stops when the server cannot be asked. */
    private suspend fun steps(assets: List<RemoteId>, ask: suspend (List<RemoteId>) -> Unit, patch: Transaction.(List<RemoteId>) -> Unit): Performing {
      val waiting = ArrayDeque(assets.distinct().chunked(step))
      // Every refused photo costs about this many more requests; a whole selection of them is not looked for one by one.
      var budget = SPLITS
      while (waiting.isNotEmpty()) {
        val part = waiting.removeFirst()
        when (val error = attempt(patch = { patch(part) }) { ask(part) }) {
          null -> succeed(part)
          else -> when {
            !MutationServer.mayBeAboutOne(error) -> {
              fail(part, error)
              while (waiting.isNotEmpty()) fail(waiting.removeFirst(), error)
            }
            part.size == 1 || budget-- <= 0 -> fail(part, error)
            else -> part.chunked((part.size + 1) / 2).asReversed().forEach(waiting::addFirst)
          }
        }
      }
      return this
    }

    /** In steps, with an answer for each photo. */
    private suspend fun answered(
      assets: List<RemoteId>,
      ask: suspend (List<RemoteId>) -> Map<RemoteId, AppError>,
      patch: Transaction.(List<RemoteId>) -> Unit = {},
    ): Performing {
      val parts = assets.distinct().chunked(step)
      for ((i, part) in parts.withIndex()) {
        var refused = emptyMap<RemoteId, AppError>()
        val error = attempt(patch = { patch(part - refused.keys) }) { refused = ask(part) }
        if (error != null) {
          parts.drop(i).forEach { fail(it, error) }
          break
        }
        succeed(part - refused.keys)
        for ((asset, reason) in refused) if (asset in part) fail(listOf(asset), reason)
      }
      return this
    }

    /** In one request: it is done or it is not. */
    private suspend fun whole(assets: List<RemoteId>, ask: suspend () -> Unit, patch: Transaction.() -> Unit): Performing {
      val error = attempt(patch) { ask() }
      return if (error == null) succeed(assets) else fail(assets, error)
    }

    /** Null when the server did it. Nothing is written of a session that has ended, nor into another account's tables. */
    private suspend fun attempt(patch: (Transaction.() -> Unit)? = null, ask: suspend () -> Unit): AppError? = try {
      val outcome = sessions.run(session, { ask() }) {
        if (patch != null) db.write(urgent = true) { if (belongsTo(session.account)) patch() }
      }
      if (outcome == Outcome.Committed) null else AppError.Unauthorized
    } catch (e: CancellationException) {
      throw e
    } catch (e: AppException) {
      e.error
    }

    private fun succeed(assets: List<RemoteId>): Performing {
      done += assets
      task.done(assets.size)
      return this
    }

    private fun fail(assets: List<RemoteId>, reason: AppError): Performing {
      error = error ?: reason
      assets.forEach { failed[it] = reason }
      if (assets.isNotEmpty()) task.failed(reason, assets.size)
      return this
    }

    private fun result(deviceDeleted: Int = 0, deviceKept: Int = 0, counted: Int = done.size, undo: ((List<RemoteId>) -> Mutation)? = null) =
      MutationResult(done, failed, if (done.isEmpty()) null else undo?.invoke(done), false, deviceDeleted, deviceKept, counted, error)
  }

  override suspend fun setProfilePicture(png: ByteArray): AppError? = scope.async {
    val session = (sessions.state.value as? SessionState.Active)?.session ?: return@async AppError.Unauthorized
    try {
      var answer = ""
      val outcome = sessions.run(session, { answer = connection.sendFile(session, listOf("users", "profile-image"), "file", "profile-picture.png", "image/png", png) }) {
        db.write(urgent = true) { if (belongsTo(session.account)) patchProfilePicture(session.account.userId, changedAt(answer)) }
      }
      if (outcome == Outcome.Committed) null.also { onChanged() } else AppError.Unauthorized
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      MutationServer.errorOf(e)
    }
  }.await()

  private fun changedAt(answer: String): Long =
    (SyncServer.parse(answer)?.get("profileChangedAt") as? JsonPrimitive)?.content?.let(::parseTime) ?: now()

  private companion object {
    /** The server takes a thousand favorites at once; and what is confirmed shows step by step. */
    const val STEP = 500
    const val SPLITS = 100
  }
}
