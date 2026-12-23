package de.opennoodle.gallery.core.rest.notifications

import de.opennoodle.gallery.core.http.ApiRequest
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.rest.bool
import de.opennoodle.gallery.core.rest.id
import de.opennoodle.gallery.core.rest.json
import de.opennoodle.gallery.core.rest.rows
import de.opennoodle.gallery.core.rest.text
import de.opennoodle.gallery.core.rest.time
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.time.Instant

/** What the phone tells the server it may do. */
enum class DevicePermission(val wire: String) { Allowed("allowed"), Provisional("provisional"), Denied("denied") }

/** One kind as the server has it for the user: a newer server lists kinds this version does not know, which are kept and not shown. */
data class KindPreference(val kind: String, val value: String, val allowed: List<String>, val default: String)

data class NoticePreferences(val kinds: List<KindPreference>) {
  fun value(kind: NoticeKind): String? = kinds.firstOrNull { it.kind == kind.wire }?.value

  /** Of a kind the server does not list: nothing comes of it anyway. */
  fun isOn(kind: NoticeKind): Boolean = value(kind).let { it != null && it != OFF }

  fun with(kind: NoticeKind, value: String) = NoticePreferences(kinds.map { if (it.kind == kind.wire) it.copy(value = value) else it })

  companion object {
    const val ON = "on"
    const val OFF = "off"
    const val DAILY = "daily"
    const val WEEKLY = "weekly"
  }
}

/** The caller's own settings of one space. [mutedUntil] in the past is no mute. */
data class SpaceNotify(val space: RemoteId, val name: String, val on: Boolean, val mutedUntil: Long?) {
  fun isMuted(now: Long) = mutedUntil != null && mutedUntil > now
}

sealed interface SpaceChange {
  /** On, and no longer muted. */
  data object On : SpaceChange

  data object Off : SpaceChange

  data class MuteUntil(val at: Long) : SpaceChange
}

/** Gallery's notification endpoints and upstream's rows (`specs/2026-12-14-mobile-notifications-design.md`, "API contract"). */
interface NotificationServer {
  /** When this session first checked in. */
  suspend fun checkIn(permission: DevicePermission): Long

  suspend fun preferences(): NoticePreferences

  suspend fun setPreference(kind: NoticeKind, value: String): NoticePreferences

  suspend fun unread(): Unread

  suspend fun markRead(ids: Collection<RemoteId>, at: Long)

  suspend fun spaces(): List<SpaceNotify>

  suspend fun setSpace(space: RemoteId, change: SpaceChange)

  /** False where the server answers that it is not there or not to be seen; throws where it cannot be asked. */
  suspend fun exists(destination: Destination): Boolean
}

class LiveNotificationServer(private val transport: suspend () -> HttpTransport) : NotificationServer {
  private suspend fun ask(method: String, path: List<String>, body: JsonObject? = null, query: List<Pair<String, Any?>> = emptyList()) =
    transport().json(method, path, body, query)

  private fun answer(json: Any?): JsonObject = json as? JsonObject ?: throw AppException(AppError.Unreachable)

  override suspend fun checkIn(permission: DevicePermission): Long {
    val body = buildJsonObject {
      put("platform", "android")
      put("permission", permission.wire)
    }
    return answer(ask("POST", NOTIFY + listOf("devices", "check-in"), body)).time("registeredAt") ?: throw AppException(AppError.Unreachable)
  }

  override suspend fun preferences(): NoticePreferences = preferences(answer(ask("GET", NOTIFY + "preferences")))

  override suspend fun setPreference(kind: NoticeKind, value: String): NoticePreferences =
    preferences(answer(ask("PATCH", NOTIFY + "preferences", buildJsonObject { putJsonObject("values") { put(kind.wire, value) } })))

  private fun preferences(json: JsonObject) = NoticePreferences(
    json.rows("kinds").mapNotNull { row ->
      val kind = row.text("kind") ?: return@mapNotNull null
      val allowed = (row["allowedValues"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
      KindPreference(kind, row.text("value") ?: row.text("default") ?: return@mapNotNull null, allowed, row.text("default").orEmpty())
    },
  )

  override suspend fun unread(): Unread {
    val rows = transport().rows(listOf("notifications"), listOf("unread" to true, "type" to "Custom"))
    return Unread(rows.mapNotNull { it.id("id") }.toSet(), rows.mapNotNull(::galleryRow))
  }

  override suspend fun markRead(ids: Collection<RemoteId>, at: Long) {
    if (ids.isEmpty()) return
    val body = buildJsonObject {
      putJsonArray("ids") { ids.forEach { add(JsonPrimitive("$it")) } }
      put("readAt", Instant.ofEpochMilli(at).toString())
    }
    transport().execute(ApiRequest("PUT", listOf("notifications"), body = body.toString()))
  }

  override suspend fun spaces(): List<SpaceNotify> = transport().rows(SPACES).mapNotNull { space ->
    val id = space.id("id") ?: return@mapNotNull null
    // Only the caller's own row carries them.
    val own = space.rows("members").firstOrNull { it.containsKey("notifyNewAssets") }
    SpaceNotify(id, ServerText.line(space.text("name")), own?.bool("notifyNewAssets") ?: true, own?.time("notifyMutedUntil"))
  }

  override suspend fun setSpace(space: RemoteId, change: SpaceChange) {
    val body = buildJsonObject {
      when (change) {
        SpaceChange.On -> {
          put("notifyNewAssets", true)
          put("notifyMutedUntil", JsonNull)
        }
        SpaceChange.Off -> put("notifyNewAssets", false)
        is SpaceChange.MuteUntil -> put("notifyMutedUntil", Instant.ofEpochMilli(change.at).toString())
      }
    }
    transport().execute(ApiRequest("PATCH", SPACES + listOf("$space", "members", "me", "preferences"), body = body.toString()))
  }

  override suspend fun exists(destination: Destination): Boolean {
    val path = when (destination) {
      is Destination.Space -> SPACES + "${destination.id}"
      is Destination.Memory -> listOf("memories", "${destination.id}")
      Destination.Cleanup, Destination.App -> return true
    }
    return try {
      transport().execute(ApiRequest("GET", path))
      true
    } catch (e: AppException) {
      if (e.error == AppError.Forbidden || e.error == AppError.Gone || e.error is AppError.Validation) false else throw e
    }
  }

  private companion object {
    val NOTIFY = listOf("gallery", "notifications")
    val SPACES = listOf("shared-spaces")
  }
}
