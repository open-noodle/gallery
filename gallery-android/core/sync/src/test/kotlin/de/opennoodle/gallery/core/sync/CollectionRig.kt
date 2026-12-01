package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.AlbumLink
import de.opennoodle.gallery.core.api.CollectionLists
import de.opennoodle.gallery.core.api.CollectionUploads
import de.opennoodle.gallery.core.api.PeopleFilter
import de.opennoodle.gallery.core.api.ServerList
import de.opennoodle.gallery.core.api.ServerListState
import de.opennoodle.gallery.core.api.ServerLists
import de.opennoodle.gallery.core.api.ServerMember
import de.opennoodle.gallery.core.api.ServerSpace
import de.opennoodle.gallery.core.api.ServerUser
import de.opennoodle.gallery.core.api.SpaceActivity
import de.opennoodle.gallery.core.api.SpacePerson
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.api.SyncStatusPort
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import java.util.concurrent.atomic.AtomicInteger

/** A server's lists, as a test says them. */
internal class SaidLists : CollectionLists {
  class Said<T> : ServerList<T> {
    val current = MutableStateFlow(ServerListState<T>())
    override val state: StateFlow<ServerListState<T>> = current
    override suspend fun refresh(): AppError? = null
    override suspend fun loadMore(): AppError? = null
  }

  private val all = HashMap<String, Said<*>>()

  @Suppress("UNCHECKED_CAST")
  private fun <T> of(key: String) = all.getOrPut(key) { Said<T>() } as Said<T>

  override val spaces = Said<List<ServerSpace>>()
  override val users = Said<List<ServerUser>>()
  override fun space(id: RemoteId): Said<ServerSpace> = of("space $id")
  override fun members(space: RemoteId): Said<List<ServerMember>> = of("members $space")
  override fun activity(space: RemoteId): Said<List<SpaceActivity>> = of("activity $space")
  override fun people(space: RemoteId, filter: PeopleFilter): Said<List<SpacePerson>> = of("people $space")
  override fun albumLinks(album: RemoteId): Said<List<AlbumLink>> = of("links $album")
}

/** A sync that is only asked for. */
internal class AskedSync : SyncStatusPort {
  val asked = AtomicInteger()
  override val status = MutableStateFlow(SyncStatus())
  override val preferences: Flow<Nothing?> = emptyFlow()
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
