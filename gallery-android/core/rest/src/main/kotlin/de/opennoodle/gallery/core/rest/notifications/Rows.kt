package de.opennoodle.gallery.core.rest.notifications

import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.rest.id
import de.opennoodle.gallery.core.rest.int
import de.opennoodle.gallery.core.rest.text
import de.opennoodle.gallery.core.rest.time
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The kinds of notification the server writes, by their `kind` key (`specs/2026-12-14-mobile-notifications-design.md`, "API contract").
 * One this version does not know is left in the web's bell.
 */
enum class NoticeKind(val wire: String) {
  SpaceNewAssets("spaceNewAssets"), SpaceInvite("spaceInvite"), Memory("memory"), Cleanup("cleanup");

  companion object {
    fun of(wire: String?): NoticeKind? = entries.firstOrNull { it.wire == wire }
  }
}

/** What a row is about, from its `data.gallery`. Names are the server's text and go through [ServerText]. */
sealed interface NoticeTarget {
  val kind: NoticeKind

  data class SpaceAssets(val space: RemoteId, val spaceName: String, val actorNames: List<String>, val actorCount: Int, val count: Int) : NoticeTarget {
    override val kind get() = NoticeKind.SpaceNewAssets
  }

  data class Invite(val space: RemoteId, val spaceName: String, val inviterName: String) : NoticeTarget {
    override val kind get() = NoticeKind.SpaceInvite
  }

  data class Memory(val memory: RemoteId, val memoryType: String?, val yearsAgo: Int?, val assetCount: Int) : NoticeTarget {
    override val kind get() = NoticeKind.Memory
  }

  data class Cleanup(val newCount: Int) : NoticeTarget {
    override val kind get() = NoticeKind.Cleanup
  }
}

/** Where opening a notification leads. Carried by the notification itself, as text: [encode], [decode]. */
sealed interface Destination {
  data class Space(val id: RemoteId) : Destination

  data class Memory(val id: RemoteId) : Destination

  data object Cleanup : Destination

  /** The summary of many: the app as it is. */
  data object App : Destination

  fun encode(): String = when (this) {
    is Space -> "space:$id"
    is Memory -> "memory:$id"
    Cleanup -> "cleanup"
    App -> "app"
  }

  companion object {
    fun of(target: NoticeTarget): Destination = when (target) {
      is NoticeTarget.SpaceAssets -> Space(target.space)
      is NoticeTarget.Invite -> Space(target.space)
      is NoticeTarget.Memory -> Memory(target.memory)
      is NoticeTarget.Cleanup -> Cleanup
    }

    fun decode(text: String?): Destination? {
      val id = text?.substringAfter(':', "")?.let(RemoteId::parse)
      return when (text?.substringBefore(':')) {
        "space" -> id?.let(::Space)
        "memory" -> id?.let(::Memory)
        "cleanup" -> Cleanup
        "app" -> App
        else -> null
      }
    }
  }
}

/** A Gallery row of upstream's `notification` table. [title] is the server's English, for when the app has nothing better. */
data class GalleryRow(val id: RemoteId, val createdAt: Long, val title: String, val expiresAt: Long?, val target: NoticeTarget) {
  val kind: NoticeKind get() = target.kind
}

/** Every unread `Custom` row by its id, Gallery's or not, and those of them this version knows. */
data class Unread(val ids: Set<RemoteId>, val rows: List<GalleryRow>)

/** Null for anything but a Gallery row of a known kind and version 1. A field that is missing is no reason to drop it, an id is. */
fun galleryRow(json: JsonObject): GalleryRow? {
  val id = json.id("id") ?: return null
  val gallery = (json["data"] as? JsonObject)?.get("gallery") as? JsonObject ?: return null
  if (gallery.int("v") != 1) return null
  fun names(name: String) = (gallery[name] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.let(ServerText::line) }
  fun name(name: String) = ServerText.line(gallery.text(name))
  val target = when (NoticeKind.of(gallery.text("kind"))) {
    NoticeKind.SpaceNewAssets -> NoticeTarget.SpaceAssets(
      gallery.id("spaceId") ?: return null, name("spaceName"), names("actorNames").take(3), gallery.int("actorCount") ?: 1, gallery.int("count") ?: 1,
    )
    NoticeKind.SpaceInvite -> NoticeTarget.Invite(gallery.id("spaceId") ?: return null, name("spaceName"), name("inviterName"))
    NoticeKind.Memory -> NoticeTarget.Memory(gallery.id("memoryId") ?: return null, gallery.text("memoryType"), gallery.int("yearsAgo"), gallery.int("assetCount") ?: 0)
    NoticeKind.Cleanup -> NoticeTarget.Cleanup(gallery.int("newCount") ?: 0)
    null -> return null
  }
  return GalleryRow(id, json.time("createdAt") ?: 0, ServerText.line(json.text("title")), gallery.time("expiresAt"), target)
}
