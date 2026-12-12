package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.CollectionUploads
import de.opennoodle.gallery.core.api.ServerLists
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.api.SyncStatusPort
import de.opennoodle.gallery.core.api.UserPreferences
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.SaidLists
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import java.util.concurrent.atomic.AtomicInteger

/** A sync that is only asked for. */
internal class AskedSync : SyncStatusPort {
  val asked = AtomicInteger()
  override val status = MutableStateFlow(SyncStatus())
  override val preferences = MutableStateFlow<UserPreferences?>(null)
  override val edited: Flow<RemoteId> = emptyFlow()
  override suspend fun sync() = true
  override suspend fun resync() = true
  override fun request() {
    asked.incrementAndGet()
  }
}

/** Albums and spaces of a [Rig]. */
internal class CollectionRig(val rig: Rig, uploads: CollectionUploads? = null, step: Int = 500) {
  val lists = SaidLists()
  val sync = AskedSync()
  val registry = ServerLists(rig.scope, rig.sessions, rig.connection.link, rig.cache)
  val collections = if (uploads == null) {
    Collections(rig.scope, rig.sessions, rig.connection, rig.db, lists, registry, sync, log = { _, text, e -> rig.logged += "$text $e" }, now = { rig.now }, step = step)
  } else {
    Collections(rig.scope, rig.sessions, rig.connection, rig.db, lists, registry, sync, uploads, { _, text, e -> rig.logged += "$text $e" }, { rig.now }, step)
  }
}
