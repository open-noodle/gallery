package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.CopyCheck
import de.opennoodle.gallery.core.api.CopyRefusal
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.Session
import kotlinx.coroutines.CancellationException

/**
 * Asks the server about every copy, now (33.4). That it calls a checksum a duplicate is not enough: it does so for a photo the user
 * resolved as one, of which it keeps another file. So the asset it names is looked at: the user's own, these bytes, not in the trash.
 * What could not be asked stays.
 */
internal class ServerCopyCheck(private val session: () -> Session?, private val server: (Session) -> BackupServer) : CopyCheck {
  override suspend fun refusals(copies: Map<DeviceKey, ByteArray>): Map<DeviceKey, CopyRefusal> {
    val now = session() ?: return copies.mapValues { CopyRefusal.NotOnServer }
    val out = LinkedHashMap<DeviceKey, CopyRefusal>()
    for (part in copies.entries.chunked(STEP)) {
      val asked = try {
        val server = server(now)
        val answers = server.check(part.map { Sha1(it.value) })
        part.mapIndexed { i, (key, sha1) -> key to refusal(server, now, Sha1(sha1), answers[i]) }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        part.map { it.key to CopyRefusal.NotOnServer }
      }
      for ((key, refusal) in asked) if (refusal != null) out[key] = refusal
    }
    return out
  }

  private suspend fun refusal(server: BackupServer, session: Session, sha1: Sha1, answer: CheckAnswer?): CopyRefusal? {
    val has = answer as? CheckAnswer.Has ?: return CopyRefusal.NotOnServer
    if (has.isTrashed) return CopyRefusal.NotOnServer
    val found = server.asset(has.id) as? AssetAnswer.Found ?: return CopyRefusal.NotOnServer
    return when {
      found.isTrashed || found.owner != session.account.userId -> CopyRefusal.NotOnServer
      found.sha1 != sha1 -> CopyRefusal.Differs
      else -> null
    }
  }

  private companion object {
    const val STEP = 500
  }
}
