package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SpaceRole
import kotlinx.serialization.Serializable
import java.time.LocalDate

// What the server says of spaces beyond what it syncs, as [CollectionLists] keeps it. Times are epoch milliseconds; what an older
// server does not say is null, and grants nothing.

@Serializable
data class ServerSpace(
  val id: RemoteId,
  val name: String,
  val createdBy: RemoteId,
  val description: String? = null,
  val color: String? = null,
  val createdAt: Long = 0,
  val updatedAt: Long = 0,
  val lastActivityAt: Long? = null,
  val photos: Int? = null,
  val albums: Int? = null,
  val recent: List<RemoteId> = emptyList(),
  val members: List<ServerMember> = emptyList(),
  val newPhotos: Int? = null,
  val lastContributor: String? = null,
  val hasPeople: Boolean? = null,
  val hasPets: Boolean? = null,
  val management: ServerManagement? = null,
)

@Serializable
data class ServerManagement(
  val editorsCanAddMembers: Boolean? = null,
  val editorsCanChangeRoles: Boolean? = null,
  val serverEditorsCanAddMembers: Boolean = false,
  val serverEditorsCanChangeRoles: Boolean = false,
  val canAddMembers: Boolean = false,
  val canChangeRoles: Boolean = false,
) {
  fun toManagement() = MemberManagement(
    editorsCanAddMembers, editorsCanChangeRoles, serverEditorsCanAddMembers, serverEditorsCanChangeRoles, canAddMembers, canChangeRoles,
  )
}

/** [role] as the server names it. */
@Serializable
data class ServerMember(
  val user: RemoteId,
  val name: String,
  val email: String = "",
  val role: String? = null,
  val joinedAt: Long = 0,
  val showsInTimeline: Boolean = true,
  val hasPicture: Boolean = false,
  val pictureChangedAt: Long = 0,
  val avatarColor: String? = null,
  val contributions: Int? = null,
  val lastActiveAt: Long? = null,
  /** By [MemberPreference.wire]; one the server did not say is not here, and an older server does not have it. */
  val preferences: Map<String, Boolean> = emptyMap(),
) {
  val spaceRole: SpaceRole? get() = SpaceRole.of(role)
}

/** [data] is the kind's own, by name, as text. An unknown [type] is shown as nothing. */
@Serializable
data class SpaceActivity(
  val id: RemoteId,
  val type: String,
  val createdAt: Long,
  val user: RemoteId? = null,
  val userName: String? = null,
  val data: Map<String, String> = emptyMap(),
)

/**
 * Somebody as a list of people has them: the viewer's own, or with a [space] its profile. [birthDate] is midnight UTC of the day.
 * [photos] is null where the server counts none.
 */
@Serializable
data class ServerPerson(
  val id: RemoteId,
  val space: RemoteId? = null,
  val name: String,
  val photos: Int? = null,
  val birthDate: Long? = null,
  val updatedAt: Long? = null,
  val isPet: Boolean = false,
  val isFavorite: Boolean = false,
  val filterId: String? = null,
) {
  fun toPerson(): Person {
    val ref = PersonRef(id, space)
    return Person(ref, name, birthDate?.let { LocalDate.ofEpochDay(Math.floorDiv(it, DAY)) }, updatedAt, photos, isFavorite, isPet, filterId ?: ref.filterId)
  }
}

private const val DAY = 86_400_000L

@Serializable
data class AlbumLink(val space: RemoteId, val spaceName: String, val linkedBy: RemoteId? = null, val showsInSpace: Boolean = true)

@Serializable
data class ServerUser(
  val id: RemoteId,
  val name: String,
  val email: String = "",
  val avatarColor: String? = null,
  val hasPicture: Boolean = false,
  val pictureChangedAt: Long = 0,
)

/**
 * [space] with what the server has said of it since. What was synced counts where both know it: it is at least as new, and there
 * without the server.
 */
fun Space.with(server: ServerSpace?, members: List<ServerMember>? = null, details: ServerSpace? = null): Space {
  val known = members?.associateBy { it.user }
  return Space(
    id, name, description, color, createdBy, cover, coverCropY, hasPeople, hasPets, lastActivityAt, createdAt, updatedAt,
    if (known == null) this.members else this.members.map { member ->
      val more = known[member.user.id] ?: return@map member
      SpaceMember(member.user, member.role, member.joinedAt, member.showsInTimeline, more.contributions, more.lastActiveAt)
    },
    photos, albums, recent, role, showsInTimeline, server?.newPhotos, server?.lastContributor,
    (details?.management ?: server?.management)?.toManagement(),
  )
}

/** One the server has and that has not been synced yet. Pictures come with the sync. */
fun ServerSpace.unsynced(viewer: RemoteId): Space {
  val mine = members.firstOrNull { it.user == viewer }
  return Space(
    id, name, description, color, createdBy, null, null, hasPeople ?: true, hasPets ?: true, lastActivityAt, createdAt, updatedAt,
    members.map { SpaceMember(CollectionUser(it.user, it.name, it.email, it.avatarColor ?: "primary", it.hasPicture, it.pictureChangedAt), it.spaceRole, it.joinedAt, it.showsInTimeline) },
    photos ?: 0, albums ?: 0, emptyList(), spaceRole(createdBy, mine?.spaceRole, viewer), mine?.showsInTimeline ?: true, newPhotos, lastContributor,
    management?.toManagement(),
  )
}
