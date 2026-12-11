package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AlbumRole
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.SpaceRole
import java.time.Instant
import java.util.UUID

/** Albums and spaces by short names, from which their ids follow. */
object Given {
  fun id(name: String): RemoteId = RemoteId.parse(UUID.nameUUIDFromBytes(name.toByteArray()).toString())!!
  fun at(text: String): Long = Instant.parse(if ('T' in text) text else "${text}T00:00:00Z").toEpochMilli()

  fun user(name: String) = CollectionUser(id(name), name, "$name@test.local", "primary", false, 0)

  fun cover(name: String) = AssetDetails(
    AssetRef(RowKey(0, name.hashCode().toLong()), id("photo $name")), id("me"), AssetKind.Image, "$name.jpg", 0, null, null, null, null, false, false, null,
    false, false, AssetVisibility.Timeline, null, null, null, null, null, null, 0,
  )

  fun album(
    name: String, owner: String? = "me", role: AlbumRole? = if (owner == "me") AlbumRole.Owner else AlbumRole.Editor, description: String = "",
    photos: Int = 0, created: String = "2026-01-01", updated: String = "2026-01-01", first: String? = null, last: String? = null,
  ) = Album(
    id(name), name, description, at(created), at(updated), null, true, AlbumOrder.NewestFirst, photos, first?.let(::at), last?.let(::at),
    owner?.let(::user), role, false,
  )

  fun member(name: String, role: SpaceRole?) = SpaceMember(user(name), role, 0, true)

  fun space(
    name: String, role: SpaceRole? = SpaceRole.Owner, createdBy: String = "somebody", members: List<SpaceMember> = emptyList(),
    management: MemberManagement? = null,
  ) = Space(id(name), name, null, null, id(createdBy), null, null, true, true, null, 0, 0, members, 0, 0, emptyList(), role, true, null, null, management)

  fun folder(name: String, parent: String? = null) = SpaceFolder(id(name), parent?.let(::id), name)

  fun spaceAlbum(
    name: String, folder: String? = null, updated: String = "2026-01-01", last: String? = null, hasCover: Boolean = true, description: String? = null,
  ) = SpaceAlbum(
    id(name), id("space"), name, description, if (hasCover) cover(name) else null, true, false, folder?.let(::id), 0, 0, at(updated), 0, null,
    last?.let(::at), AlbumOrder.NewestFirst,
  )

  /** The current Gallery. */
  val everything = Capabilities(Capability.entries.toSet(), loaded = true)
  val context = CollectionContext(id("me"), everything, Policy())
}
