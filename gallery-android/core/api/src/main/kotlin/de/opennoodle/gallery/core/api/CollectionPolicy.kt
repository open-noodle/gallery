package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AlbumRole
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SpaceRole

// Who may do what with albums and spaces. Pure: the server decides in the end, and this only says what is offered. What is not
// known, a role or a capability, grants nothing.

/** Everything but the role that collections depend on. */
class CollectionContext(
  val viewer: RemoteId?,
  val capabilities: Capabilities = Capabilities.Unknown,
  val policy: Policy = Policy.Denied,
  val isOnline: Boolean = true,
)

sealed interface CollectionAccess {
  data object Hidden : CollectionAccess

  data class Disabled(val reason: DisabledReason) : CollectionAccess

  data object Allowed : CollectionAccess
}

enum class AlbumOperation {
  View, Edit, AddPhotos, RemovePhotos, SetCover, ChangeOrder, SetActivity, AddUsers, RemoveUsers, Leave, ShareLink, LinkToSpace,
  UnlinkFromSpace, Delete,

  /** Keeping it at the top of the list, from Immich 4 on (`ServerFeatureLevel.albumPinning`). */
  Pin,
}

fun albumAccess(operation: AlbumOperation, role: AlbumRole?, context: CollectionContext): CollectionAccess {
  if (operation == AlbumOperation.View) return if (role != null) CollectionAccess.Allowed else CollectionAccess.Hidden
  val isOwner = role == AlbumRole.Owner
  val offered = when (operation) {
    AlbumOperation.View -> true
    // An editor's older server refuses.
    AlbumOperation.Edit -> isOwner || role == AlbumRole.Editor && Capability.AlbumEditors in context.capabilities
    AlbumOperation.AddPhotos -> isOwner || role == AlbumRole.Editor
    AlbumOperation.Leave -> role == AlbumRole.Editor || role == AlbumRole.Viewer
    AlbumOperation.LinkToSpace, AlbumOperation.UnlinkFromSpace -> isOwner && Capability.SpaceAlbums in context.capabilities
    AlbumOperation.Pin -> isOwner && Capability.AlbumPinning in context.capabilities
    AlbumOperation.RemovePhotos, AlbumOperation.SetCover, AlbumOperation.ChangeOrder, AlbumOperation.SetActivity, AlbumOperation.AddUsers,
    AlbumOperation.RemoveUsers, AlbumOperation.ShareLink, AlbumOperation.Delete,
    -> isOwner
  }
  return context.access(offered)
}

enum class SpaceOperation {
  View, ViewMembers, ViewPeople, ViewAlbums, ShowInTimeline, SetPreferences, HideAlbumFromMyTimeline, Leave,
  Edit, AddPhotos, RemovePhotos, ShareLink, SetCover, EditPeople,
  CreateAlbum, LinkAlbum, UnlinkAlbum, ShowAlbumInSpace, AddToAlbum, RemoveFromAlbum, CreateFolder, EditFolder, MoveAlbum,
  AddMembers, ChangeRoles, SetMemberPermissions, RemoveMembers, Delete,
}

/**
 * [role] of the viewer, see [spaceRole]. [management] is null where the server has none, or it has not been read: then owners
 * alone manage members. [hasPeople]: the space recognizes faces. [album] is the viewer's own role in the album that it is about: its
 * owner takes it back out of a space, and its owner and editors change its photos, whatever they are in the space
 * (`shared-space.service.ts` `unlinkAlbum`, `access.ts` `AlbumAssetCreate` and `AlbumAssetDelete`; `fixtures/collection_access`).
 */
fun spaceAccess(
  operation: SpaceOperation,
  role: SpaceRole?,
  context: CollectionContext,
  management: MemberManagement? = null,
  hasPeople: Boolean = true,
  album: AlbumRole? = null,
): CollectionAccess {
  if (role == null || Capability.SharedSpaces !in context.capabilities) return CollectionAccess.Hidden
  val isOwner = role == SpaceRole.Owner
  val isEditor = isOwner || role == SpaceRole.Editor
  val hasAlbums = Capability.SpaceAlbums in context.capabilities
  val hasFolders = hasAlbums && Capability.SpaceAlbumFolders in context.capabilities
  return when (operation) {
    SpaceOperation.View -> CollectionAccess.Allowed
    // To look at: what was known last is there without the server.
    SpaceOperation.ViewMembers -> context.looking(true)
    SpaceOperation.ViewPeople -> context.looking(hasPeople)
    SpaceOperation.ViewAlbums -> context.looking(hasAlbums)

    SpaceOperation.ShowInTimeline, SpaceOperation.SetPreferences -> context.access(true)
    SpaceOperation.HideAlbumFromMyTimeline -> context.access(hasAlbums && Capability.SpaceAlbumHiding in context.capabilities)
    SpaceOperation.Leave -> context.access(!isOwner)

    SpaceOperation.Edit, SpaceOperation.AddPhotos, SpaceOperation.RemovePhotos, SpaceOperation.ShareLink, SpaceOperation.SetCover -> context.access(isEditor)
    SpaceOperation.EditPeople -> context.access(isEditor && hasPeople)

    SpaceOperation.CreateAlbum, SpaceOperation.LinkAlbum, SpaceOperation.ShowAlbumInSpace -> context.access(isEditor && hasAlbums)
    SpaceOperation.UnlinkAlbum -> context.access((isEditor || album == AlbumRole.Owner) && hasAlbums)
    SpaceOperation.AddToAlbum, SpaceOperation.RemoveFromAlbum -> context.access((isEditor || album.mayWrite) && hasAlbums)
    SpaceOperation.CreateFolder, SpaceOperation.EditFolder, SpaceOperation.MoveAlbum -> context.access(isEditor && hasFolders)

    SpaceOperation.AddMembers -> context.managing(management?.canAddMembers ?: isOwner)
    SpaceOperation.ChangeRoles -> context.managing(management?.canChangeRoles ?: isOwner)
    SpaceOperation.SetMemberPermissions -> context.managing(isOwner && management != null)
    SpaceOperation.RemoveMembers -> context.managing(isOwner)
    SpaceOperation.Delete -> context.access(isOwner)
  }
}

/** Adds and removes its photos. */
internal val AlbumRole?.mayWrite: Boolean get() = this == AlbumRole.Owner || this == AlbumRole.Editor

private fun CollectionContext.looking(offered: Boolean) =
  if (offered && !policy.readOnly) CollectionAccess.Allowed else CollectionAccess.Hidden

private fun CollectionContext.access(offered: Boolean) = when {
  !offered || policy.readOnly -> CollectionAccess.Hidden
  !isOnline -> CollectionAccess.Disabled(DisabledReason.Offline)
  else -> CollectionAccess.Allowed
}

/** Members are known as they were last, and cannot be changed then. */
private fun CollectionContext.managing(offered: Boolean) =
  if (offered && isOnline && !policy.readOnly) CollectionAccess.Allowed else CollectionAccess.Hidden

/** Sharing one's photos with somebody, and taking it back. Who does is known without the server. */
fun partnerAccess(context: CollectionContext): CollectionAccess = context.access(context.viewer != null)

/** Making, changing and deleting links. */
fun linkAccess(context: CollectionContext): CollectionAccess = context.access(context.viewer != null)

/** Likes and comments are for those an album is shared with, while its owner lets them. */
fun hasActivity(album: Album): Boolean = album.isActivityEnabled && album.isShared

/** Saying something about an album or a photo in it. Disabled too while its owner does not want it: what was said stays to read. */
fun activityAccess(album: Album, context: CollectionContext): CollectionAccess = when {
  context.viewer != null && !context.policy.readOnly && !album.isActivityEnabled -> CollectionAccess.Disabled(DisabledReason.TurnedOff)
  else -> context.access(context.viewer != null)
}

/** One's own, and in one's own album everybody's. */
fun mayRemoveActivity(by: RemoteId?, album: Album, context: CollectionContext): Boolean =
  context.viewer != null && (by == context.viewer || album.role == AlbumRole.Owner) && context.access(true) == CollectionAccess.Allowed

/** Whom the viewer can begin to share with: whoever is not theirs already. One who shares theirs is among them. */
fun partnerCandidates(users: List<ServerUser>, partners: Partners, viewer: RemoteId?): List<ServerUser> {
  val already = partners.sharedWith.mapTo(HashSet()) { it.user.id }
  return users.filter { it.id != viewer && it.id !in already }.sortedWith(compareBy({ it.name.lowercase() }, { it.id.toString() }))
}

/** Whoever made a space owns it, also where their own membership has not arrived. Nobody signed in has no role. */
fun spaceRole(createdBy: RemoteId, member: SpaceRole?, viewer: RemoteId?): SpaceRole? = when (viewer) {
  null -> null
  createdBy -> SpaceRole.Owner
  else -> member
}

/** A long press on the card of a space. A viewer gets no menu: it would be empty. */
fun spaceCardActions(role: SpaceRole?, context: CollectionContext): List<SpaceOperation> =
  listOf(SpaceOperation.Edit, SpaceOperation.Delete).filter { spaceAccess(it, role, context) != CollectionAccess.Hidden }

/** Naming a person of a space. Where the space is not known the server decides (`space_editable_provider`). */
fun mayEditSpacePerson(space: Space?): Boolean = space == null || space.role == SpaceRole.Editor || space.role == SpaceRole.Owner

enum class PersonOperation { View, EditName, EditBirthday, EditPicture }

/**
 * The viewer's own person is theirs. One of a space belongs to it: its owners and editors name them, and others look. [space] is
 * null while it is not known, which the server then decides. Choosing favorites, hiding and merging is not for phones.
 */
fun personAccess(operation: PersonOperation, person: PersonRef, space: Space?, context: CollectionContext): CollectionAccess = when {
  operation == PersonOperation.View -> context.looking(true)
  // Whoever names them chooses it, as on the web. Only a Gallery server lists their faces.
  operation == PersonOperation.EditPicture && Capability.SharedSpaces !in context.capabilities -> CollectionAccess.Hidden
  person.space == null -> context.access(true)
  Capability.SharedSpaces !in context.capabilities -> CollectionAccess.Hidden
  else -> context.access(mayEditSpacePerson(space?.takeIf { it.id == person.space }))
}

enum class MemberAction { MakeEditor, MakeViewer, Remove, Leave }

/** What tapping [member] offers. An owner is never touched here, nor somebody whose role is not known. */
fun memberActions(space: Space, member: SpaceMember, context: CollectionContext): Set<MemberAction> {
  val isSelf = member.user.id == context.viewer
  fun allowed(operation: SpaceOperation) =
    spaceAccess(operation, space.role, context, space.management) == CollectionAccess.Allowed
  return buildSet {
    val target = spaceRole(space.createdBy, member.role, member.user.id)
    if (!isSelf && (target == SpaceRole.Editor || target == SpaceRole.Viewer)) {
      if (allowed(SpaceOperation.ChangeRoles)) addAll(listOf(MemberAction.MakeEditor, MemberAction.MakeViewer))
      if (allowed(SpaceOperation.RemoveMembers)) add(MemberAction.Remove)
    }
    if (isSelf && allowed(SpaceOperation.Leave)) add(MemberAction.Leave)
  }
}

/** The albums a picker offers for photos. One whose role is not known is offered: hiding what may well work would say nothing. */
fun albumsToAddTo(albums: List<Album>): List<Album> = albums.filter { it.role != AlbumRole.Viewer }

/** The spaces a picker offers, by name, without the one it was opened from ([except]). */
fun spacesToAddTo(spaces: List<Space>, context: CollectionContext, query: String = "", except: RemoteId? = null): List<Space> {
  val words = query.trim().lowercase()
  return spaces.filter {
    it.id != except && spaceAccess(SpaceOperation.AddPhotos, it.role, context) != CollectionAccess.Hidden && words in it.name.lowercase()
  }.sortedWith(compareBy({ it.name.lowercase() }, { it.id.toString() }))
}

/** The albums that can be linked to a space: the viewer's own, or theirs to edit, and not linked yet. */
fun albumsToLink(albums: List<Album>, linked: Set<RemoteId>, query: String = ""): List<Album> {
  val words = query.trim().lowercase()
  return albums.filter {
    (it.role == AlbumRole.Owner || it.role == AlbumRole.Editor) && it.id !in linked && words in it.name.lowercase()
  }
}

/** The spaces an album can be linked to. */
fun spacesToLinkTo(spaces: List<Space>, context: CollectionContext): List<Space> =
  spacesToAddTo(spaces, context).filter { spaceAccess(SpaceOperation.LinkAlbum, it.role, context) != CollectionAccess.Hidden }

/** What a removal from a space has to say. */
sealed interface SpaceRemovalMessage {
  data class Removed(val count: Int) : SpaceRemovalMessage

  /** They are in albums of the space. */
  data class KeptByAlbums(val count: Int, val albums: List<String>) : SpaceRemovalMessage

  /** A library of the space brings them. */
  data class KeptByLibrary(val count: Int) : SpaceRemovalMessage

  /** It could not be found out why. */
  data object Kept : SpaceRemovalMessage
}

val SpaceRemoval.message: SpaceRemovalMessage
  get() = when {
    kept == 0 -> SpaceRemovalMessage.Removed(removed.size)
    albums == null -> SpaceRemovalMessage.Kept
    albums.isEmpty() -> SpaceRemovalMessage.KeptByLibrary(kept)
    else -> SpaceRemovalMessage.KeptByAlbums(kept, albums)
  }
