package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.core.db.CoreDatabase
import de.opennoodle.gallery.core.db.Transaction
import de.opennoodle.gallery.core.db.beginReset
import de.opennoodle.gallery.core.db.beginStream
import de.opennoodle.gallery.core.db.completeSync
import de.opennoodle.gallery.core.db.hasReceived
import de.opennoodle.gallery.core.db.mayHaveMissedDeletions
import de.opennoodle.gallery.core.db.noteAck
import de.opennoodle.gallery.core.db.prune
import de.opennoodle.gallery.core.db.startSession
import de.opennoodle.gallery.core.db.sweep
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.Session
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZoneId

internal sealed interface SyncResult {
  /** A whole stream. [held] are types whose lines could not be read; the server keeps them for a version that can. */
  data class Complete(val held: Set<String>) : SyncResult

  /** The server ended the stream without `SyncCompleteV1`: nothing is known to be missing, so nothing was removed. */
  data object Incomplete : SyncResult
}

/** Where a test may stop the process. */
internal fun interface Faults {
  suspend fun at(step: String)
}

/**
 * One sync of one session: write, then acknowledge, in the order of the stream (4.4). One at a time: a cancelled one has written
 * its last before the next begins, or it could put older rows over newer ones.
 */
internal class SyncEngine(
  private val db: CoreDatabase,
  private val now: () -> Long,
  private val zone: () -> ZoneId,
  private val log: (LogLevel, String) -> Unit,
  private val faults: Faults = Faults { },
  private val onProgress: (SyncEntity, Int) -> Unit = { _, _ -> },
  private val steps: Int = 2_000,
) {
  /** Something may have lost its last path since the last [prune]; after a start nobody knows. */
  @Volatile private var pruneDue = true
  private val running = Mutex()

  /** Streams begun so far, see [between]. */
  @Volatile private var begun = 0L

  /**
   * What an event heard now is to be compared with in [between]: null while a stream runs, which may or may not bring what the
   * event says.
   */
  fun heardAt(): Long? = if (running.isLocked) null else begun

  /**
   * [block] while no stream runs, given what [heardAt] says now. An event heard before a stream began is older than what that
   * stream brought, and must not be written over it.
   */
  suspend fun <T> between(block: suspend (now: Long) -> T): T = running.withLock { block(begun) }

  /** Rows were written by other means than a stream. */
  fun rowsChanged() {
    pruneDue = true
  }

  /** Everything again, with what is here staying visible meanwhile. */
  suspend fun forget(session: Session) = running.withLock {
    db.write {
      startSession(session)
      beginReset()
    }
  }

  suspend fun sync(session: Session, server: SyncServer, facts: SyncServerFacts): SyncResult = running.withLock {
    val types = requestTypes(facts)
    db.write { startSession(session) }
    if (db.read { mayHaveMissedDeletions(now()) }) db.write { beginReset() }
    faults.at("started")
    // A reset ends the stream that asks for it; the next one starts over.
    repeat(2) {
      val end = stream(session, server, types) ?: return@withLock SyncResult.Incomplete
      if (end is SyncResult.Complete) return@withLock end
    }
    throw AppException(AppError.Bug(IllegalStateException("the server asked for a second reset")))
  }

  /** Null when the stream just ends, [SyncResult.Incomplete] when it must be opened again. */
  private suspend fun stream(session: Session, server: SyncServer, types: List<SyncRequest>): SyncResult? {
    var end: SyncResult? = null
    // Nothing received: the server's checkpoints, if it has any for this session, are of rows that are not here.
    val reset = !db.read { hasReceived() }
    // From here on nothing the user changes is from before this stream.
    begun++
    db.write { beginStream() }
    server.stream(types, reset).collect { run ->
      suspend fun write(block: Transaction.() -> Unit) {
        db.write {
          block()
          faults.at("writing ${run.entity}")
        }
        faults.at("written ${run.entity}")
      }
      when (run.entity) {
        SyncEntity.SyncResetV1 -> {
          write { beginReset() }
          end = SyncResult.Incomplete
        }
        SyncEntity.SyncCompleteV1 -> {
          complete(session, run, spacePeopleSynced(types, run.held)) { block -> write(block) }
          end = SyncResult.Complete(run.held)
        }
        else -> {
          write {
            write(run.changes, Viewer(session.account.userId, now(), zone()))
            for ((type, ack) in run.acks) noteAck(type, ack)
          }
          if (run.entity != SyncEntity.SyncAckV1) pruneDue = true
        }
      }
      onProgress(run.entity, run.changes.size)
      if (run.acks.isNotEmpty()) {
        server.ack(run.acks.values)
        faults.at("acked ${run.entity}")
      }
    }
    return end
  }

  private suspend fun complete(session: Session, run: Run, spacePeople: Boolean, write: suspend (Transaction.() -> Unit) -> Unit) {
    val held = heldBack(run.held)
    while (db.write { sweep(steps, held.keep) } > 0) faults.at("swept")
    // A type that could not be read may be a path to what would now be removed.
    if (pruneDue && run.held.isEmpty()) {
      pruneDue = false
      try {
        pruneAll(session)
      } catch (e: Throwable) {
        pruneDue = true
        throw e
      }
    }
    write {
      completeSync(session, now(), held, spacePeople)
      for ((type, ack) in run.acks) noteAck(type, ack)
    }
  }

  private suspend fun pruneAll(session: Session) {
    var removed = 0
    while (true) {
      val now = db.write { prune(session.account.userId, steps) }
      if (now == 0) break
      removed += now
      faults.at("pruned")
    }
    if (removed > 0) log(LogLevel.Info, "$removed photos are out of reach")
  }
}
