package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AlbumRole
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.SpaceRole
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.Flow
import java.time.LocalDate

// Albums and spaces. What is read here is what was synced, so it is all there without the server; what only the server
// knows is added where it has said it, see [CollectionLists]. Times are epoch milliseconds.

class CollectionUser(
  val id: RemoteId,
  val name: String,
  val email: String,
  /** As the server names it. */
  val avatarColor: String,
  val hasPicture: Boolean,
  val pictureChangedAt: Long,
)

enum class AlbumOrder { NewestFirst, OldestFirst }

class Album(
  val id: RemoteId,
  val name: String,
  val description: String,
  val createdAt: Long,
  val updatedAt: Long,
  /** The chosen one, or else the newest photo. Never one that may not be shown. */
  val cover: AssetDetails?,
  val isActivityEnabled: Boolean,
  val order: AlbumOrder,
  /** As many as its page shows, stacks unfolded. */
  val photos: Int,
  /** Wall clock of the first and the last of them, as if it were UTC. */
  val firstAt: Long?,
  val lastAt: Long?,
  /** Null when their account has not been synced. */
  val owner: CollectionUser?,
  val role: AlbumRole?,
  /** With anybody besides its owner. */
  val isShared: Boolean,
  /** Its owner keeps it at the top of everybody's list (`AlbumsV3`; false where the server has no pinning). */
  val isPinned: Boolean = false,
)

class AlbumMember(val user: CollectionUser, val role: AlbumRole?)

/** [members] begin with the owner. */
class AlbumDetails(val album: Album, val members: List<AlbumMember>)

/** What a member chooses for themselves in a space, by the name the server gives it. */
enum class MemberPreference(val wire: String) {
  /** Names and birthdays the member gave to people may name the same people in the space. */
  SharePersonNames("sharePersonMetadata"),

  /** The other members see the member's favorites on the space's photos (specs/2026-12-05-shared-favorites-design.md). */
  ShareFavorites("shareFavorites"),
}

class SpaceMember(
  val user: CollectionUser,
  /** Null for one this version does not know, or when it has not arrived. */
  val role: SpaceRole?,
  val joinedAt: Long,
  val showsInTimeline: Boolean,
  /** Photos they brought, and when they last did, where the server has said it. */
  val contributions: Int? = null,
  val lastActiveAt: Long? = null,
)

class Space(
  val id: RemoteId,
  val name: String,
  val description: String?,
  /** As the server names it. */
  val color: String?,
  val createdBy: RemoteId,
  /** The chosen one. */
  val cover: AssetDetails?,
  val coverCropY: Int?,
  val hasPeople: Boolean,
  val hasPets: Boolean,
  val lastActivityAt: Long?,
  val createdAt: Long,
  val updatedAt: Long,
  /** Owners first, then by name. */
  val members: List<SpaceMember>,
  /** As many as its page shows. */
  val photos: Int,
  val albums: Int,
  /** The newest photos, at most four, for a card without a cover. */
  val recent: List<AssetDetails>,
  val role: SpaceRole?,
  /** Of the viewer's timeline. */
  val showsInTimeline: Boolean,
  /** Since the viewer last looked, and who added the last of them. Null where the server has not said it. */
  val newPhotos: Int? = null,
  val lastContributor: String? = null,
  val management: MemberManagement? = null,
)

/** One of two things a space's owner may let its editors do. */
enum class MemberPermission { EditorsAddMembers, EditorsChangeRoles }

/** [canAddMembers] and [canChangeRoles] are the server's decision for the viewer. Null settings follow the server's default. */
class MemberManagement(
  val editorsCanAddMembers: Boolean?,
  val editorsCanChangeRoles: Boolean?,
  val serverEditorsCanAddMembers: Boolean,
  val serverEditorsCanChangeRoles: Boolean,
  val canAddMembers: Boolean,
  val canChangeRoles: Boolean,
) {
  fun setting(permission: MemberPermission): Boolean? = when (permission) {
    MemberPermission.EditorsAddMembers -> editorsCanAddMembers
    MemberPermission.EditorsChangeRoles -> editorsCanChangeRoles
  }

  fun serverDefault(permission: MemberPermission): Boolean = when (permission) {
    MemberPermission.EditorsAddMembers -> serverEditorsCanAddMembers
    MemberPermission.EditorsChangeRoles -> serverEditorsCanChangeRoles
  }
}

/** An album in a space. Its members may not be the album's, so it may be no [Album] of the viewer. */
class SpaceAlbum(
  val id: RemoteId,
  val space: RemoteId,
  val name: String,
  val description: String?,
  val cover: AssetDetails?,
  /** Among the photos of the space, for everybody. */
  val showsInSpace: Boolean,
  /** By the viewer, from the viewer's own timeline. */
  val isHiddenFromMyTimeline: Boolean,
  val folder: RemoteId?,
  val photos: Int,
  val linkedAt: Long,
  val updatedAt: Long,
  val createdAt: Long,
  /** Midnight UTC of the days of the first and the last photo. */
  val firstDay: Long?,
  val lastDay: Long?,
  val order: AlbumOrder,
)

/** [inTimeline]: their photos are among those of whoever they share with. Only those who are shared with choose that. */
class Partner(val user: CollectionUser, val inTimeline: Boolean)

/** By name, both. */
class Partners(
  /** Those the viewer shares their photos with. */
  val sharedWith: List<Partner>,
  /** Those who share theirs with the viewer. */
  val sharedBy: List<Partner>,
) {
  companion object {
    val None = Partners(emptyList(), emptyList())
  }
}

class SpaceFolder(val id: RemoteId, val parent: RemoteId?, val name: String)

class SpaceAlbums(val albums: List<SpaceAlbum>, val folders: List<SpaceFolder>) {
  companion object {
    val None = SpaceAlbums(emptyList(), emptyList())
  }
}

/** A space the viewer may take some of a selection out of. */
class RemovableSpace(val id: RemoteId, val name: String, val color: String?, val assets: List<RemoteId>)

/** Where photos can be put. */
sealed interface CollectionTarget {
  data class Album(val album: RemoteId) : CollectionTarget

  /** Not through any album of it. */
  data class Space(val space: RemoteId) : CollectionTarget

  data class SpaceAlbum(val space: RemoteId, val album: RemoteId) : CollectionTarget
}

/** What came of adding photos. Nothing of it was done twice: asking again for [left] is enough. */
class AddResult(
  /** New there. */
  val added: List<RemoteId>,
  /** There before. */
  val already: List<RemoteId>,
  /** Uploaded first, and then added, whether or not the app stays open. */
  val uploading: List<DeviceKey>,
  val failed: Map<RemoteId, AppError>,
  /** What is neither there nor on its way: it stays selected. */
  val left: List<AssetRef>,
  /** The first failure. */
  val error: AppError? = failed.values.firstOrNull(),
) {
  val isSuccess: Boolean get() = error == null && left.isEmpty()

  /** Something went in, or is on its way, whatever happened to the rest: a picker closes on it. */
  val hasAdded: Boolean get() = added.isNotEmpty() || uploading.isNotEmpty()
}

/** What removing photos from a space did. [albums] hold those [kept]: empty when a library does, null when it is not known. */
class SpaceRemoval(val removed: List<RemoteId>, val kept: Int, val albums: List<String>?)

/**
 * What the user changes about albums and spaces. Each needs the server; what it confirmed shows at once, and nothing is kept for
 * later: offline edits could conflict.
 */
sealed interface CollectionChange {
  /** [device] are uploaded first and added after. */
  data class CreateAlbum(
    val name: String, val description: String = "", val assets: List<RemoteId> = emptyList(), val device: List<DeviceKey> = emptyList(),
  ) : CollectionChange

  /** Null leaves a thing as it is; an empty [description] clears it. */
  data class EditAlbum(
    val album: RemoteId, val name: String? = null, val description: String? = null, val createdAt: Long? = null,
    val order: AlbumOrder? = null, val isActivityEnabled: Boolean? = null, val cover: RemoteId? = null, val isPinned: Boolean? = null,
  ) : CollectionChange

  data class DeleteAlbum(val album: RemoteId) : CollectionChange

  /** The viewer's own tags on it, whoever's album it is: [add] and new ones of these names put on, [remove] taken off. */
  data class TagAlbum(
    val album: RemoteId, val add: Set<RemoteId> = emptySet(), val made: Set<String> = emptySet(), val remove: Set<RemoteId> = emptySet(),
  ) : CollectionChange
  data class LeaveAlbum(val album: RemoteId) : CollectionChange

  /** As editors, which is what the server makes of them. */
  data class AddAlbumUsers(val album: RemoteId, val users: List<RemoteId>) : CollectionChange
  data class RemoveAlbumUser(val album: RemoteId, val user: RemoteId) : CollectionChange

  data class CreateSpace(val name: String, val description: String? = null) : CollectionChange

  /** Null leaves a thing as it is; an empty [description] clears it. A [cover] must be one of the space's photos. */
  data class EditSpace(
    val space: RemoteId, val name: String? = null, val description: String? = null, val color: String? = null, val cover: RemoteId? = null,
  ) : CollectionChange
  data class DeleteSpace(val space: RemoteId) : CollectionChange
  data class LeaveSpace(val space: RemoteId) : CollectionChange

  /** The viewer's own choice, for their own timeline. */
  data class ShowSpaceInTimeline(val space: RemoteId, val show: Boolean) : CollectionChange

  /** What the viewer chooses for themselves in it, never for somebody else. */
  data class SetMemberPreference(val space: RemoteId, val preference: MemberPreference, val on: Boolean) : CollectionChange

  /** What is new in it is not any more. */
  data class SpaceViewed(val space: RemoteId) : CollectionChange

  /** As viewers; roles are changed after. One at a time, so some may be in when another fails. */
  data class AddSpaceMembers(val space: RemoteId, val users: List<RemoteId>) : CollectionChange
  data class RemoveSpaceMember(val space: RemoteId, val user: RemoteId) : CollectionChange
  data class SetSpaceRole(val space: RemoteId, val user: RemoteId, val role: SpaceRole) : CollectionChange

  /** Null is what the server's default says. */
  data class SetMemberPermission(val space: RemoteId, val permission: MemberPermission, val allowed: Boolean?) : CollectionChange

  data class LinkAlbums(val space: RemoteId, val albums: List<RemoteId>, val folder: RemoteId? = null) : CollectionChange
  data class UnlinkAlbum(val space: RemoteId, val album: RemoteId) : CollectionChange

  /** An album that is made in a space: made, then linked. See [CollectionResult.created] when only the first went well. */
  data class CreateSpaceAlbum(val space: RemoteId, val name: String, val folder: RemoteId? = null) : CollectionChange

  /** Among the photos of the space, for everybody. */
  data class ShowAlbumInSpace(val space: RemoteId, val album: RemoteId, val show: Boolean) : CollectionChange

  /** From the viewer's own timeline. */
  data class HideAlbumFromMyTimeline(val space: RemoteId, val album: RemoteId, val hide: Boolean) : CollectionChange

  data class CreateFolder(val space: RemoteId, val name: String, val parent: RemoteId? = null) : CollectionChange
  data class RenameFolder(val space: RemoteId, val folder: RemoteId, val name: String) : CollectionChange

  /** Null is the space itself. */
  data class MoveFolder(val space: RemoteId, val folder: RemoteId, val parent: RemoteId?) : CollectionChange

  /** What is in it moves one level up. */
  data class DeleteFolder(val space: RemoteId, val folder: RemoteId) : CollectionChange

  /**
   * Null leaves a thing as it is; an empty [name] takes it away. The viewer's own person is theirs to edit, one of a space its
   * editors': each has its endpoint, and neither takes the other's.
   */
  data class EditPerson(val person: PersonRef, val name: String? = null, val birthDate: LocalDate? = null) : CollectionChange

  /** One of their faces becomes their picture: [face], or else theirs on the photo [asset]. For whoever may [EditPerson]. */
  data class SetPersonPicture(val person: PersonRef, val face: RemoteId? = null, val asset: RemoteId? = null) : CollectionChange

  /** Null is the space itself. */
  data class MoveSpaceAlbum(val space: RemoteId, val album: RemoteId, val folder: RemoteId?) : CollectionChange

  /** All of the viewer's photos, but those archived, locked or in the trash. */
  data class AddPartner(val user: RemoteId) : CollectionChange
  data class RemovePartner(val user: RemoteId) : CollectionChange

  /** The photos of one who shares theirs, in the viewer's own timeline. */
  data class ShowPartnerInTimeline(val user: RemoteId, val show: Boolean) : CollectionChange
}

class CollectionResult(
  val error: AppError? = null,
  /** The album, space or folder that was made, also when what was to follow failed; the face that became somebody's picture. */
  val created: RemoteId? = null,
  /** Of several users or albums, those it was done for, and why not for the others. */
  val done: List<RemoteId> = emptyList(),
  val failed: Map<RemoteId, AppError> = emptyMap(),
  /** The person's `updatedAt` with their new picture. */
  val version: Long? = null,
) {
  val isSuccess: Boolean get() = error == null && failed.isEmpty()
}

/** What is wrong with the name or the place of a folder. */
enum class FolderProblem { TooDeep, TooMany, NameTaken }

/**
 * The server says all of them with a 400 and a sentence, so these words are a contract with it (`space_album_folder_errors.dart`).
 * "is limited to" is also in the sentence about depth, which therefore goes first.
 */
fun folderProblem(error: AppError?): FolderProblem? {
  val message = (error as? AppError.Validation)?.message ?: return null
  return when {
    "nesting is limited to" in message -> FolderProblem.TooDeep
    "is limited to" in message && "folders" in message -> FolderProblem.TooMany
    "already exists here" in message -> FolderProblem.NameTaken
    else -> null
  }
}

/** Albums, spaces and people. */
interface CollectionsPort {
  val people: PeopleCollection

  val places: PlacesCollection get() = NoPlaces

  val memories: Memories get() = Memories.None

  /**
   * Every album the viewer owns or is a member of. [sortAlbums] orders them. Opened again it begins with what it was last, as does
   * [spaces], unless the user has changed something since.
   */
  val albums: Flow<List<Album>>

  /** Null when it is not here: not synced yet, or gone. */
  fun album(id: RemoteId): Flow<AlbumDetails?>

  /** The photos of [album] that a photo picker locks. */
  suspend fun rowsOf(album: RemoteId): Set<RowKey>

  /** The viewer's albums that hold [asset]. */
  suspend fun albumsWith(asset: RemoteId): List<Album>

  /** What the details of [asset] show without the server, and anew when it changes; null where it is not here. */
  fun photoInfo(asset: RemoteId): Flow<PhotoInfo?> = NoPhotoInfo

  /** The text the server read in [asset] and shows, anew when it changes; none where nothing was read or it is not here. */
  fun photoText(asset: RemoteId): Flow<List<PhotoText>> = NoPhotoText

  val tags: TagsCollection get() = TagsCollection.None

  /** Every space the viewer is a member of. */
  val spaces: Flow<List<Space>>

  fun space(id: RemoteId): Flow<Space?>

  fun spaceAlbums(space: RemoteId): Flow<SpaceAlbums>

  /** Those the viewer may take some of [assets] out of: the one that holds most first, then by name. */
  suspend fun removableSpaces(assets: Collection<RemoteId>): List<RemovableSpace>

  /** A space that gives [asset] to the viewer, through itself or a library, as the server looks it up. */
  suspend fun spaceOf(asset: RemoteId): RemoteId?

  /** Who shares their photos with whom, as far as it is about the viewer. Opened again it begins with what it was last. */
  val partners: Flow<Partners>

  val lists: CollectionLists

  /**
   * Begins at once and goes on whatever becomes of the caller. Those about the same album or space run in the order they came;
   * one that is already running is not begun again.
   */
  fun start(change: CollectionChange): Deferred<CollectionResult>

  /**
   * Puts [photos] into [target]. Those only on this phone are handed to the uploader with it. A space takes photos of the
   * viewer's only, see [spaceTargets], and all of a request or none.
   */
  fun add(target: CollectionTarget, photos: List<AssetRef>): Deferred<AddResult>

  /** Every photo has to be the viewer's, see [spaceTargets]. */
  suspend fun addToSpace(space: RemoteId, assets: List<RemoteId>): MutationResult

  /** Photos that a linked album or library brings stay; fails with an [de.opennoodle.gallery.core.model.AppException]. */
  suspend fun removeFromSpace(space: RemoteId, assets: List<RemoteId>): SpaceRemoval

  /** How many photos would leave the viewer's timeline, and how many stay through another way in. Null when it cannot be asked. */
  suspend fun hidePreview(space: RemoteId, album: RemoteId? = null): HidePreview?

  /** Uploads on their way into [target]. */
  fun pendingUploads(target: CollectionTarget): Flow<List<PendingUpload>>
}

class HidePreview(val hidden: Int, val retained: Int?)

/** [fraction] of the bytes. */
class PendingUpload(val file: DeviceKey, val name: String, val fraction: Double, val error: AppError?)

/** The uploader, as far as collections need it. What it accepted is uploaded and added though the app is closed. */
interface CollectionUploads {
  /** Returns those it took; a file that is gone is not among them. */
  suspend fun request(files: Collection<DeviceKey>, into: CollectionTarget): Set<DeviceKey>

  fun pending(into: CollectionTarget): Flow<List<PendingUpload>>

  /** Tries again those that failed. */
  suspend fun retry(into: CollectionTarget)

  /** Forgets those that failed. */
  suspend fun dismissFailed(into: CollectionTarget)
}

/** What only the server knows of spaces and albums: shown as it was last, with its age, and read again when it may have changed. */
interface CollectionLists {
  /** Everything a card of the Spaces page adds. */
  val spaces: ServerList<List<ServerSpace>>

  /** Read anew with each visit: what editors may do with members can change while the app runs. */
  fun space(id: RemoteId): ServerList<ServerSpace>

  fun members(space: RemoteId): ServerList<List<ServerMember>>

  /** Newest first, in pages. */
  fun activity(space: RemoteId): ServerList<List<SpaceActivity>>

  /** All of them: the lists of people are sorted here, and half of one cannot be. With a [space] its own. */
  fun people(space: RemoteId?, filter: PeopleFilter = PeopleFilter.All): ServerList<List<ServerPerson>>

  /** One of a space. */
  fun person(space: RemoteId, id: RemoteId): ServerList<ServerPerson>

  /** The photos of one of a space. */
  fun photosOf(space: RemoteId, person: RemoteId): ServerList<List<RemoteId>>

  /** The spaces an album of the viewer's own is in. The server tells nobody else. */
  fun albumLinks(album: RemoteId): ServerList<List<AlbumLink>>

  /** All of the viewer's tags, with their albums. None of it where the server does not know tags on albums. */
  val albumTags: ServerList<List<AlbumTag>>

  /** Accounts the viewer may add to an album or a space: everyone but the viewer. */
  val users: ServerList<List<ServerUser>>
}

/** What a change touches, for [ServerLists.invalidate]. */
object CollectionTopics {
  const val SPACES = "spaces"
  const val USERS = "users"
  const val ALBUM_TAGS = "album-tags"

  /** Every list of people: one name may show in several, because spaces share them. */
  const val PEOPLE = "people"

  /** The list of everybody, which spaces are part of. */
  const val EVERYBODY = "everybody"

  fun space(id: RemoteId) = "space:$id"
  fun members(space: RemoteId) = "members:$space"
  fun activity(space: RemoteId) = "activity:$space"
  fun people(space: RemoteId) = "people:$space"
  fun albumLinks(album: RemoteId) = "links:$album"

  /** What is not read here is synced. A space that is gone has nothing to read. */
  fun of(change: CollectionChange): Set<String> = when (change) {
    is CollectionChange.CreateAlbum, is CollectionChange.EditAlbum, is CollectionChange.LeaveAlbum, is CollectionChange.AddAlbumUsers,
    is CollectionChange.RemoveAlbumUser,
    -> emptySet()
    is CollectionChange.DeleteAlbum -> setOf(SPACES)
    is CollectionChange.TagAlbum -> setOf(ALBUM_TAGS)
    is CollectionChange.CreateSpace, is CollectionChange.SpaceViewed -> setOf(SPACES)
    is CollectionChange.DeleteSpace, is CollectionChange.LeaveSpace -> setOf(SPACES, EVERYBODY)
    is CollectionChange.EditSpace -> setOf(SPACES, space(change.space), activity(change.space))
    is CollectionChange.ShowSpaceInTimeline -> setOf(members(change.space), EVERYBODY)
    is CollectionChange.SetMemberPreference -> setOf(members(change.space))
    is CollectionChange.AddSpaceMembers -> membership(change.space)
    is CollectionChange.RemoveSpaceMember -> membership(change.space)
    is CollectionChange.SetSpaceRole -> membership(change.space)
    is CollectionChange.SetMemberPermission -> setOf(SPACES, space(change.space))
    is CollectionChange.LinkAlbums -> linking(change.space) + change.albums.map(::albumLinks)
    is CollectionChange.UnlinkAlbum -> linking(change.space) + albumLinks(change.album)
    is CollectionChange.CreateSpaceAlbum -> setOf(SPACES, space(change.space), activity(change.space))
    is CollectionChange.ShowAlbumInSpace -> setOf(SPACES, space(change.space), albumLinks(change.album))
    is CollectionChange.EditPerson -> setOfNotNull(PEOPLE, change.person.space?.let(::activity))
    is CollectionChange.SetPersonPicture -> setOf(PEOPLE)
    is CollectionChange.HideAlbumFromMyTimeline, is CollectionChange.CreateFolder, is CollectionChange.RenameFolder, is CollectionChange.MoveFolder,
    is CollectionChange.DeleteFolder, is CollectionChange.MoveSpaceAlbum, is CollectionChange.AddPartner, is CollectionChange.RemovePartner,
    is CollectionChange.ShowPartnerInTimeline,
    -> emptySet()
  }

  /** Photos came or went. */
  fun photosOf(space: RemoteId) = setOf(SPACES, space(space), members(space), activity(space), people(space), EVERYBODY)

  private fun linking(space: RemoteId) = setOf(SPACES, space(space), activity(space), people(space), EVERYBODY)

  private fun membership(space: RemoteId) = setOf(SPACES, space(space), members(space), activity(space))
}
