package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SessionStore
import de.opennoodle.gallery.core.api.StoredSession
import de.opennoodle.gallery.core.api.UnfinishedEnd
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

/**
 * The session in two files. Who is signed in is readable without the key, so that a session whose secret is lost can still
 * be ended in order. The secret is sealed in a file of its own, which can be deleted when nothing can be written, and
 * names the session it belongs to, so that it can never be taken for another's.
 */
class FileSessionStore(
  private val file: File,
  private val cipher: SecretCipher,
  private val log: FileLog,
  private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val now: () -> Long = System::currentTimeMillis,
) : SessionStore {
  /** [servers] are the addresses of one server, each confirmed by the user, as hashes: this file is not sealed. */
  @Serializable
  private data class KnownAccount(val userId: String, val local: String, val servers: Set<String>)

  @Serializable
  private data class Content(
    val state: SessionState = SessionState.SignedOut,
    val lastGeneration: Long = 0,
    val unfinished: UnfinishedEnd? = null,
    /** Outlives the sign-out, so the same user of the same server gets the same account back. */
    val known: List<KnownAccount> = emptyList(),
  )

  @Serializable
  private class Sealed(val session: Session, val secret: SessionSecret)

  private val secretFile = File(file.parentFile, "${file.name}.secret")
  private val access = Mutex()

  override suspend fun load(): StoredSession = access.withLock {
    withContext(dispatcher) {
      val content = read()
      val session = (content.state as? SessionState.Active)?.session
      StoredSession(content.state, content.lastGeneration, content.unfinished, session?.let(::open))
    }
  }

  override suspend fun save(stored: StoredSession) = access.withLock {
    withContext(dispatcher) {
      val secret = stored.secret
      val session = (stored.state as? SessionState.Active)?.session
      if (secret == null || session == null) {
        destroy()
      } else {
        val plain = storageJson.encodeToString(Sealed.serializer(), Sealed(session, secret)).encodeToByteArray()
        secretFile.replaceWith(cipher.seal(plain))
      }
      write(read().copy(state = stored.state, lastGeneration = stored.lastGeneration, unfinished = stored.unfinished))
    }
  }

  override suspend fun destroySecret() = access.withLock { withContext(dispatcher) { destroy() } }

  /**
   * The account of [userId] on the server at [endpoint]: new at the first sign-in, the same at every later one. A server has
   * no id of its own, so it is known by the addresses the user confirmed for it.
   */
  suspend fun accountOf(userId: RemoteId, endpoint: String): AccountKey = access.withLock {
    withContext(dispatcher) {
      val content = read()
      val url = endpoint.toHttpUrl()
      val here = hash(url.origin)
      // The same server, or the same before it had https.
      val mine = listOf(url.origin, "http://${url.origin.substringAfter("://")}", "http://${url.origin.substringAfter("://").removeSuffix(":443")}:80")
        .take(if (url.isHttps) 3 else 1).map(::hash)
      val known = content.known.firstOrNull { it.userId == "$userId" && it.servers.any(mine::contains) }
      val account = known ?: KnownAccount("$userId", UUID.randomUUID().toString(), emptySet())
      if (here !in account.servers) write(content.copy(known = content.known - account + account.copy(servers = account.servers + here)))
      AccountKey(userId, account.local)
    }
  }

  /** The user, or a server's own move to https, made [origin] another address of [account]. */
  suspend fun addOrigin(account: AccountKey, origin: String) = access.withLock {
    withContext(dispatcher) {
      val content = read()
      write(content.copy(known = content.known.map { if (it.local == account.local) it.copy(servers = it.servers + hash(origin)) else it }))
    }
  }

  private fun hash(origin: String) =
    MessageDigest.getInstance("SHA-256").digest(origin.encodeToByteArray()).take(16).joinToString("") { "%02x".format(it) }

  private fun open(session: Session): SessionSecret? = try {
    if (!secretFile.exists()) null else storageJson.decodeFromString(Sealed.serializer(), cipher.open(secretFile.readBytes()).decodeToString())
      .takeIf { it.session == session }?.secret
  } catch (e: Exception) {
    log.write(LogLevel.Error, "session", "opening the secret failed: ${e.javaClass.name}")
    null
  }

  private fun destroy() {
    if (secretFile.exists() && !secretFile.delete()) throw IOException("the secret cannot be deleted")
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
