package de.opennoodle.gallery.core.rest.notifications

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId

/** A server of the test's own: it keeps what it is told and fails where the test says. */
open class FakeNotificationServer : NotificationServer {
  val calls = mutableListOf<String>()
  var registeredAt = 1_000L
  var preferences = NoticePreferences(
    listOf(
      KindPreference("spaceNewAssets", "on", listOf("on", "off"), "on"), KindPreference("spaceInvite", "on", listOf("on", "off"), "on"),
      KindPreference("memory", "weekly", listOf("daily", "weekly", "off"), "weekly"), KindPreference("cleanup", "off", listOf("on", "off"), "off"),
    ),
  )
  val rows = mutableListOf<GalleryRow>()
  val read = mutableSetOf<RemoteId>()
  val spaces = mutableMapOf<RemoteId, SpaceNotify>()

  /** What a batch of ids answers, and what each id alone does: null is success. */
  var batchFails: AppError? = null
  var idFails: (RemoteId) -> AppError? = { null }
  var away = false
  var missing = setOf<RemoteId>()

  private fun reach() {
    if (away) throw AppException(AppError.Unreachable)
  }

  override suspend fun checkIn(permission: DevicePermission): Long {
    reach()
    calls += "check-in ${permission.wire}"
    return registeredAt
  }

  override suspend fun preferences(): NoticePreferences {
    reach()
    calls += "preferences"
    return preferences
  }

  override suspend fun setPreference(kind: NoticeKind, value: String): NoticePreferences {
    reach()
    calls += "set ${kind.wire} $value"
    preferences = preferences.with(kind, value)
    return preferences
  }

  override suspend fun unread(): Unread {
    reach()
    calls += "unread"
    val left = rows.filter { it.id !in read }
    return Unread(left.map { it.id }.toSet(), left)
  }

  override suspend fun markRead(ids: Collection<RemoteId>, at: Long) {
    reach()
    calls += "read ${ids.size}"
    if (ids.size > 1) batchFails?.let { throw AppException(it) }
    ids.forEach { id -> idFails(id)?.let { throw AppException(it) } }
    read += ids
  }

  override suspend fun spaces(): List<SpaceNotify> {
    reach()
    return spaces.values.toList()
  }

  override suspend fun setSpace(space: RemoteId, change: SpaceChange) {
    reach()
    calls += "space $space $change"
  }

  override suspend fun exists(destination: Destination): Boolean {
    reach()
    return when (destination) {
      is Destination.Space -> destination.id !in missing
      is Destination.Memory -> destination.id !in missing
      else -> true
    }
  }
}
