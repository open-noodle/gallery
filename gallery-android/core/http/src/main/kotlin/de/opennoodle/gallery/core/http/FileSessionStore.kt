package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SessionStore
import de.opennoodle.gallery.core.api.StoredSession
import de.opennoodle.gallery.core.api.UnfinishedEnd
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.UUID

/**
 * The session in one file. Who is signed in is readable without the key, so that a session whose secret is lost can still
 * be ended in order; endpoint and token are sealed.
 */
class FileSessionStore(
  private val file: File,
  private val cipher: SecretCipher,
  private val log: FileLog,
  private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val now: () -> Long = System::currentTimeMillis,
) : SessionStore {
  @Serializable
  private data class Content(
    val state: SessionState = SessionState.SignedOut,
    val lastGeneration: Long = 0,
    val unfinished: UnfinishedEnd? = null,
    val sealed: String? = null,
    /** Outlives the sign-out, so the same user gets the same account back. */
    val accounts: Map<String, String> = emptyMap(),
  )

  private val access = Mutex()

  override suspend fun load(): StoredSession = access.withLock {
    withContext(dispatcher) {
      val content = read()
      val secret = content.sealed?.let(::open)
      val state = content.state
      if (state is SessionState.Active && secret == null) {
        // The token is gone, as after a 401: backup stays on and waits for the same account.
        log.write(LogLevel.Warning, "session", "the stored token cannot be read, signing out")
        val account = state.session.account
        StoredSession(SessionState.Expired(account), content.lastGeneration, UnfinishedEnd(account, SessionEnd.Expired))
      } else {
        StoredSession(state, content.lastGeneration, content.unfinished, secret.takeIf { state is SessionState.Active })
      }
    }
  }

  override suspend fun save(stored: StoredSession) = access.withLock {
    withContext(dispatcher) {
      val sealed = stored.secret?.let {
        val plain = storageJson.encodeToString(SessionSecret.serializer(), it).encodeToByteArray()
        Base64.getEncoder().encodeToString(cipher.seal(plain))
      }
      write(read().copy(state = stored.state, lastGeneration = stored.lastGeneration, unfinished = stored.unfinished, sealed = sealed))
    }
  }

  /** The account of [userId] on this device: new at the user's first sign-in, the same at every later one. */
  suspend fun accountOf(userId: RemoteId): AccountKey = access.withLock {
    withContext(dispatcher) {
      val content = read()
      val known = content.accounts["$userId"]
      if (known != null) return@withContext AccountKey(userId, known)
      val local = UUID.randomUUID().toString()
      write(content.copy(accounts = content.accounts + ("$userId" to local)))
      AccountKey(userId, local)
    }
  }

  private fun open(sealed: String): SessionSecret? = try {
    storageJson.decodeFromString(SessionSecret.serializer(), cipher.open(Base64.getDecoder().decode(sealed)).decodeToString())
  } catch (e: Exception) {
    log.write(LogLevel.Error, "session", "opening the secret failed: ${e.javaClass.name}")
    null
  }

  private fun read(): Content {
    if (!file.exists()) return Content()
    return try {
      storageJson.decodeFromString(Content.serializer(), file.readText())
    } catch (e: IOException) {
      throw e
    } catch (e: Exception) {
      log.write(LogLevel.Error, "session", "the session file is unreadable: ${e.javaClass.name}")
      // The last generation is lost with it. The clock is far above any that was handed out.
      Content(lastGeneration = now())
    }
  }

  private fun write(content: Content) = file.replaceWith(storageJson.encodeToString(Content.serializer(), content).encodeToByteArray())
}
