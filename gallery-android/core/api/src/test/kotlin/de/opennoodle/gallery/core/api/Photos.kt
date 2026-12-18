package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import java.util.UUID

internal fun id(name: String) = RemoteId.parse(UUID.nameUUIDFromBytes(name.toByteArray()).toString())!!

internal val ME = id("me")

/** [onServer] without [onDevice] is the server's alone; [owner] null with both is a file as a device album shows it. */
internal fun photo(
  name: String,
  onServer: Boolean = true,
  onDevice: Boolean = false,
  owner: String? = if (onServer) "me" else null,
  kind: AssetKind = AssetKind.Image,
  visibility: AssetVisibility? = if (owner == null) null else AssetVisibility.Timeline,
  trashed: Boolean = false,
  favorite: Boolean = false,
  stack: String? = null,
) = AssetFacts(
  AssetRef(
    RowKey(0, name.hashCode().toLong()),
    if (onServer) id(name) else null,
    if (onDevice || !onServer) DeviceKey("external_primary", "1", name.hashCode().toLong()) else null,
  ),
  owner?.let(::id), kind, visibility, trashed, favorite, stack?.let(::id),
)

internal val GALLERY = Capabilities(setOf(Capability.Trash, Capability.ViewerFavorites, Capability.SharedSpaces), loaded = true)
internal val TAGS = UserPreferences(tags = true)

/** What the Flutter app could do on a current server. */
internal fun flutter(
  capabilities: Capabilities = GALLERY,
  preferences: UserPreferences? = TAGS,
  troubleshooting: Boolean = false,
  spaces: Int = 0,
  online: Boolean = true,
  deviceDeletion: Boolean = true,
  readOnly: Boolean = false,
  viewer: RemoteId? = ME,
) = ActionContext(viewer, capabilities, Policy(readOnly = readOnly), preferences, online, troubleshooting, spaces, deviceDeletion)
