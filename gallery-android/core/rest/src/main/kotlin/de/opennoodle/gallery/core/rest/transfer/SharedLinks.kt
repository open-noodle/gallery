package de.opennoodle.gallery.core.rest.transfer

import de.opennoodle.gallery.core.api.AssetFacts
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.ApiCaller
import de.opennoodle.gallery.core.rest.Field
import de.opennoodle.gallery.core.rest.model.SharedLinkCreateDto
import de.opennoodle.gallery.core.rest.model.SharedLinkType
import kotlinx.serialization.Serializable
import java.time.Instant

/**
 * A link before it is made. [space]: it is made from there, by one who may, and covers what the space shows (#1018); then
 * [contributed] photos are other members', which is said before it is made.
 */
data class LinkDraft(
  val assets: List<RemoteId>,
  val space: RemoteId? = null,
  val contributed: Int = 0,
  val description: String? = null,
  val password: String? = null,
  val slug: String? = null,
  val expiresAt: Instant? = null,
  val allowUpload: Boolean = false,
  val allowDownload: Boolean = true,
  val showMetadata: Boolean = true,
) {
  companion object {
    fun of(selection: List<AssetFacts>, viewer: RemoteId?, space: RemoteId? = null): LinkDraft {
      val onServer = selection.filter { it.isServerPhoto }
      return LinkDraft(
        onServer.mapNotNull { it.ref.remote }, space, if (space == null) 0 else onServer.count { it.owner != viewer },
      )
    }
  }
}

class CreatedLink(val id: String, val key: String, val slug: String?) {
  /** [externalDomain] is what the server's administrator has set for links. */
  fun address(server: String, externalDomain: String?): String {
    val base = (externalDomain?.ifBlank { null } ?: server).trimEnd('/')
    return if (slug.isNullOrEmpty()) "$base/share/$key" else "$base/s/$slug"
  }
}

suspend fun createLink(caller: ApiCaller, draft: LinkDraft): CreatedLink {
  fun field(text: String?) = if (text.isNullOrEmpty()) Field.Absent else Field.Present(text)
  val body = SharedLinkCreateDto(
    type = SharedLinkType.INDIVIDUAL,
    assetIds = draft.assets.map { "$it" },
    spaceId = draft.space?.toString(),
    description = field(draft.description),
    password = field(draft.password),
    slug = field(draft.slug),
    expiresAt = field(draft.expiresAt?.toString()),
    allowUpload = draft.allowUpload,
    allowDownload = draft.allowDownload,
    showMetadata = draft.showMetadata,
  )
  // Not the whole answer: an older server's photos lack fields, and the link is made by then.
  val made = caller.fetch<Made>("POST", listOf("shared-links"), body = caller.encode(body))
  return CreatedLink(made.id, made.key, made.slug)
}

@Serializable
internal class Made(val id: String, val key: String, val slug: String? = null)
