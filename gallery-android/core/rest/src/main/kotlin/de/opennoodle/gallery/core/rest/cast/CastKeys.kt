package de.opennoodle.gallery.core.rest.cast

import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.ApiCaller
import kotlinx.serialization.Serializable

/** What a receiver may fetch photos with. [secret] is never stored; [id] is, so that a pass left behind can be revoked. */
class CastPass(val id: RemoteId, val secret: String) {
  override fun toString() = "CastPass($id)"
}

/**
 * The right a television gets to fetch photos while it shows them. The Flutter app gives it a new session of the user's for 15
 * minutes (`gcast.service.dart`, `POST /sessions`) and puts that token in each address: a session can do anything the user can,
 * and can even make itself a lasting one. This is an API key that may only view and download photos (`asset.view`,
 * `asset.download`, the second because a full-size photo the browser can show is sent as the original), taken back when casting ends.
 * Every server this app speaks to has such keys, stock Immich included.
 */
class CastKeys(private val transport: HttpTransport) {
  private val api = ApiCaller(transport)

  suspend fun create(name: String): CastPass {
    val made = api.fetch<Created>("POST", listOf("api-keys"), body = api.encode(Request(name, PERMISSIONS)))
    val id = RemoteId.parse(made.apiKey.id) ?: throw AppException(AppError.Bug(IllegalStateException("key without an id")))
    if (made.secret.isBlank()) throw AppException(AppError.Bug(IllegalStateException("key without a secret")))
    return CastPass(id, made.secret)
  }

  /** A key that is gone already is fine. */
  suspend fun delete(id: RemoteId) {
    try {
      api.send("DELETE", listOf("api-keys", "$id"))
    } catch (e: AppException) {
      if (e.error != AppError.Gone && e.error !is AppError.Validation) throw e
    }
  }

  @Serializable
  private class Request(val name: String, val permissions: List<String>)

  @Serializable
  private class Created(val secret: String, val apiKey: Key)

  @Serializable
  private class Key(val id: String)

  companion object {
    val PERMISSIONS = listOf("asset.view", "asset.download")
  }
}
