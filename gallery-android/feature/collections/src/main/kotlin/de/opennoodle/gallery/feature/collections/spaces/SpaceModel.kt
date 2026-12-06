package de.opennoodle.gallery.feature.collections.spaces

import androidx.compose.runtime.Immutable
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.CollectionContext
import de.opennoodle.gallery.core.api.CollectionResult
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.MemberAction
import de.opennoodle.gallery.core.api.MemberPermission
import de.opennoodle.gallery.core.api.SelectionFiles
import de.opennoodle.gallery.core.api.ServerList
import de.opennoodle.gallery.core.api.ServerListState
import de.opennoodle.gallery.core.api.ServerUser
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.api.SpaceAlbums
import de.opennoodle.gallery.core.api.SpaceMember
import de.opennoodle.gallery.core.api.SpaceOperation
import de.opennoodle.gallery.core.api.SpaceRemoval
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.memberActions
import de.opennoodle.gallery.core.api.spaceAccess
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.feature.collections.ScopePhotos
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

@Immutable
class SpaceState(
  /** Null while it is read, and when it is not here ([isRead]): not synced yet, or gone. */
  val space: Space? = null,
  val isRead: Boolean = false,
  val context: CollectionContext = CollectionContext(null),
  val albums: SpaceAlbums = SpaceAlbums.None,
  /** Its photos may only not have arrived yet (appendix A: a sync banner, not an empty space). */
  val isFirstSync: Boolean = false,
  /** What the server last said of who is in it. */
  val members: ServerListState<*> = ServerListState<Unit>(),
) {
  fun access(operation: SpaceOperation): CollectionAccess =
    spaceAccess(operation, space?.role, context, space?.management, space?.hasPeople ?: true)

  fun actionsOn(member: SpaceMember): Set<MemberAction> = space?.let { memberActions(it, member, context) }.orEmpty()

  val isWriter: Boolean get() = space?.role == SpaceRole.Owner || space?.role == SpaceRole.Editor
}

/** A space's page, its members' page and its albums' pages, which all look at the same space. */
class SpaceModel(
  scope: CoroutineScope,
  private val collections: CollectionsPort,
  timelines: TimelinePort,
  context: Flow<CollectionContext>,
  status: Flow<SyncStatus>,
  val space: RemoteId,
  account: () -> AccountKey? = { null },
  files: SelectionFiles? = null,
  /** The space as its list had it, for its cover to stand at once while the page's own reads are still to come. */
  val known: Space? = null,
) {
  val photos = ScopePhotos(scope, timelines, TimelineScope.Space(space), account, files)

  private val members = collections.lists.members(space)

  val state: StateFlow<SpaceState> = combine(
    collections.space(space).map { it to true }.onStart { emit(null to false) },
    context,
    collections.spaceAlbums(space).onStart { emit(SpaceAlbums.None) },
    status.map { it.completedAt == null }.distinctUntilChanged(),
    members.state,
  ) { (space, isRead), context, albums, first, members -> SpaceState(space, isRead, context, albums, first, members) }
    .stateIn(scope, SharingStarted.WhileSubscribed(KEPT_MS), SpaceState())

  val users: ServerList<List<ServerUser>> get() = collections.lists.users

  /** A visit reads what only the server knows anew: what editors may do can change while the app runs. */
  suspend fun visit() {
    collections.start(CollectionChange.SpaceViewed(space))
    collections.lists.space(space).refresh()
    members.refresh()
  }

  fun showInTimeline(show: Boolean) = collections.start(CollectionChange.ShowSpaceInTimeline(space, show))

  fun edit(name: String, description: String, color: String?): Deferred<CollectionResult> =
    collections.start(CollectionChange.EditSpace(space, name.trim(), description.trim(), color))

  /** One of its photos becomes its cover. */
  fun cover(asset: RemoteId): Deferred<CollectionResult> = collections.start(CollectionChange.EditSpace(space, cover = asset))

  fun delete() = collections.start(CollectionChange.DeleteSpace(space))

  fun leave() = collections.start(CollectionChange.LeaveSpace(space))

  fun addMembers(users: List<RemoteId>) = collections.start(CollectionChange.AddSpaceMembers(space, users))

  fun removeMember(user: RemoteId) = collections.start(CollectionChange.RemoveSpaceMember(space, user))

  fun setRole(user: RemoteId, role: SpaceRole) = collections.start(CollectionChange.SetSpaceRole(space, user, role))

  fun permit(permission: MemberPermission, allowed: Boolean?) = collections.start(CollectionChange.SetMemberPermission(space, permission, allowed))

  /** What a removal did, or why nothing was. */
  suspend fun remove(assets: List<RemoteId>): Result<SpaceRemoval> = try {
    Result.success(collections.removeFromSpace(space, assets))
  } catch (e: AppException) {
    Result.failure(e)
  }

  fun change(change: CollectionChange) = collections.start(change)

  private companion object {
    const val KEPT_MS = 5_000L
  }
}

internal val Throwable.appError: AppError get() = (this as? AppException)?.error ?: AppError.Bug(this)
