package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.DeviceTrashMirroring
import de.opennoodle.gallery.core.api.MirrorConditions
import de.opennoodle.gallery.core.api.MirrorRun
import de.opennoodle.gallery.core.api.MirrorState
import de.opennoodle.gallery.core.api.TrashMirrorFacts
import de.opennoodle.gallery.core.model.Session
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Device trash mirroring (slice 33, `LocalSyncService.syncTrashedAssets`, `SyncStreamService._syncAssetTrashStatus`). What to move is
 * derived from the database each time, so a change missed while the app was closed is caught up on the next run, as Flutter's local
 * sync does. Opt-in, Android 12 and later, only with media management access; with work and no screen to ask from, it waits for the
 * app to be open. Brings back first, then moves, as Flutter does; remembers only what moved.
 */
class TrashMirror(
  private val session: () -> Session?,
  private val facts: TrashMirrorFacts,
  private val device: DeviceTrashMirroring,
  private val conditions: MirrorConditions,
  private val log: (String) -> Unit = {},
) {
  private val turn = Mutex()
  private val last = MutableStateFlow(MirrorRun(MirrorState.Off))

  /** How the last run ended. */
  val state: StateFlow<MirrorRun> = last.asStateFlow()

  suspend fun run(): MirrorRun = turn.withLock { once().also { last.value = it } }

  /** Runs on each of [triggers]: the database's changes, the app coming to the front, the setting or the permission changing. */
  fun follow(scope: CoroutineScope, triggers: Flow<Unit>): Job = scope.launch {
    triggers.conflate().collect {
      try {
        run()
      } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
      } catch (e: Exception) {
        log("mirror failed: $e")
      }
    }
  }

  private suspend fun once(): MirrorRun {
    if (!conditions.isSupported) return MirrorRun(MirrorState.Unsupported)
    if (!conditions.isOn()) return MirrorRun(MirrorState.Off)
    if (!conditions.mayManageMedia()) return MirrorRun(MirrorState.NoPermission)
    val now = session() ?: return MirrorRun(MirrorState.Checking)
    val restore = facts.toRestore(now) ?: return MirrorRun(MirrorState.Checking)
    val trash = facts.toTrash(now) ?: return MirrorRun(MirrorState.Checking)
    if (restore.isEmpty() && trash.isEmpty()) return MirrorRun(MirrorState.Done)
    // Android takes the requests from a screen: without one they would be refused, and taken for a no.
    if (!conditions.canAsk()) return MirrorRun(MirrorState.Waiting)
    var restored = 0
    if (restore.isNotEmpty()) {
      val back = device.restore(restore)
      if (back.back.isNotEmpty() || back.gone.isNotEmpty()) facts.forget(back.back + back.gone)
      restored = back.back.size
      log("brought back $restored of ${restore.size}, ${back.gone.size} no longer in the phone's trash")
    }
    var trashed = 0
    if (trash.isNotEmpty()) {
      val moved = device.trash(trash)
      if (moved.isNotEmpty()) facts.trashed(now, trash.filter { it.device in moved })
      trashed = moved.size
      log("moved $trashed of ${trash.size} to the phone's trash")
    }
    return MirrorRun(MirrorState.Done, trashed, restored)
  }
}
