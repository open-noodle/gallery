package de.opennoodle.gallery.core.rest.editor

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.CancellationException
import java.io.IOException

/** What a rotation of several photos did: [failed] says why each of the rest was not turned. */
class Rotated(val turned: List<RemoteId>, val failed: Map<RemoteId, AppError>)

/**
 * Turns photos of a selection (web `RotateAction`, Gallery's: the Flutter app has none), one after the other: each one's edits are
 * read, the turn is added and they are written back, so a crop or mirror stays. A photo with an edit of a kind this app does not
 * know is left alone ([AppError.Unsupported]): writing would replace it. The pictures follow through the sync, as after the editor.
 */
class Rotations(private val server: EditServer) {
  suspend fun turn(photos: List<RemoteId>, degrees: Int, done: (Int) -> Unit = {}): Rotated {
    val turned = mutableListOf<RemoteId>()
    val failed = LinkedHashMap<RemoteId, AppError>()
    for (photo in photos) {
      try {
        val edits = rotated(server.edits(photo), degrees) ?: throw AppException(AppError.Unsupported)
        server.saveEdits(photo, edits)
        turned += photo
      } catch (e: CancellationException) {
        throw e
      } catch (e: AppException) {
        failed[photo] = e.error
        // Without the server the rest would fail alike, each after its own wait.
        if (e.error == AppError.Unreachable || e.error == AppError.Offline) break
      } catch (_: IOException) {
        failed[photo] = AppError.Unreachable
        break
      }
      done(turned.size + failed.size)
    }
    for (photo in photos) if (photo !in turned && photo !in failed) failed[photo] = AppError.Unreachable
    return Rotated(turned, failed)
  }
}
