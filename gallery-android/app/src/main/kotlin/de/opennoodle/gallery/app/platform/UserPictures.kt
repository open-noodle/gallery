package de.opennoodle.gallery.app.platform

import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.account.PictureStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Profile pictures of others. The last one is there without the server. */
class UserPictures(
  private val store: (RemoteId) -> PictureStore?,
  private val fetch: suspend (RemoteId, version: Long) -> ByteArray,
  private val io: CoroutineDispatcher = Dispatchers.IO,
) {
  suspend fun of(user: RemoteId, version: Long): ByteArray? = withContext(io) {
    // Null while nobody is signed in.
    val kept = store(user) ?: return@withContext null
    kept.read("$version") ?: try {
      fetch(user, version).takeIf { it.isNotEmpty() }?.also { kept.write("$version", it) }
    } catch (_: AppException) {
      kept.newest()
    }
  }
}
