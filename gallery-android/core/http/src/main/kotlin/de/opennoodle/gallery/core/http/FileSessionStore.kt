package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.core.api.SessionEnd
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
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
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
  private data class KnownAccount(val userId: String, val local: String, val servers: Set<String>, val lastUsed: Long = 0)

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
      val account = session?.account ?: (content.state as? SessionState.Expired)?.account
      val ended = endMarker(content.lastGeneration)
      // Left where it is until the state says so itself, but no longer with a token in it.
      ended?.let { empty(marker(it, content.lastGeneration)) }
      val secret = if (ended == null) session?.let(::open) else null
      val reason = when {
        account == null -> null
        ended != null -> ended
        session == null || secret != null -> null
        // Missing is signed out: only a key that fails, like a 401, lets backup wait for the account.
        else -> if (secretFile.exists()) SessionEnd.Expired else SessionEnd.SignedOut
      }
      if (account == null || reason == null) return@withContext StoredSession(content.state, content.lastGeneration, content.unfinished, secret)
      val state = if (reason == SessionEnd.Expired) SessionState.Expired(account) else SessionState.SignedOut
      StoredSession(state, content.lastGeneration, UnfinishedEnd(account, reason))
    }
  }

  override suspend fun save(stored: StoredSession) = access.withLock {
    withContext(dispatcher) {
      val secret = stored.secret
      val session = (stored.state as? SessionState.Active)?.session
      if (secret == null || session == null) {
        if (secretFile.exists()) destroy(stored.unfinished?.reason ?: SessionEnd.SignedOut)
      } else {
        val plain = storageJson.encodeToString(Sealed.serializer(), Sealed(session, secret)).encodeToByteArray()
        secretFile.replaceWith(cipher.seal(plain))
      }
      write(read().copy(state = stored.state, lastGeneration = stored.lastGeneration, unfinished = stored.unfinished))
      SessionEnd.entries.forEach { reason -> markers(reason).forEach(File::delete) }
    }
  }

  override suspend fun destroySecret(reason: SessionEnd) = access.withLock { withContext(dispatcher) { destroy(reason) } }

  /** What is known of [userId] at [server], a key of `Places.accountKey`. */
  class Lookup internal constructor(
    /** The user's account on that server. */
    val account: AccountKey?,
    /** Otherwise the one the user last had, on whatever server: the same at another address, or another one. */
    val last: AccountKey?,
  )

  /**
   * A server has no id of its own, so it is known by the addresses the user confirmed for it. [before] are the same address
   * from when it had no https. An exact address decides before those, and an address belongs to one account only.
   */
  suspend fun lookUp(userId: RemoteId, server: String, before: List<String>): Lookup = access.withLock {
    withContext(dispatcher) {
      val mine = read().known.filter { it.userId == "$userId" }
      val found = mine.firstOrNull { hash(server) in it.servers } ?: mine.firstOrNull { account -> before.any { hash(it) in account.servers } }
      Lookup(found?.let { AccountKey(userId, it.local) }, mine.maxByOrNull { it.lastUsed }?.let { AccountKey(userId, it.local) })
    }
  }

  /** The first sign-in of [userId] on a server that is none of those known. */
  suspend fun newAccount(userId: RemoteId): AccountKey = AccountKey(userId, UUID.randomUUID().toString())

  /** The user, or a server's own move to https, made [server] an address of [account], and of no other. */
  suspend fun link(account: AccountKey, server: String) = access.withLock {
    withContext(dispatcher) {
      val content = read()
      val key = hash(server)
      val mine = content.known.filter { it.userId == "${account.userId}" }
      val used = (content.known.maxOfOrNull { it.lastUsed } ?: 0) + 1
      val linked = (mine.firstOrNull { it.local == account.local } ?: KnownAccount("${account.userId}", account.local, emptySet()))
        .let { it.copy(servers = it.servers + key, lastUsed = used) }
      val others = content.known.filter { it.local != account.local }
        .map { if (it.userId == linked.userId) it.copy(servers = it.servers - key) else it }
      write(content.copy(known = others + linked))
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

  /**
   * The secret's file becomes the note of why it ended, in one step that needs no space, and is then emptied. A process that
   * dies in between, or a disk that is full, still leaves the reason.
   */
  private fun destroy(reason: SessionEnd) {
    val note = marker(reason, read().lastGeneration)
    if (secretFile.exists()) {
      Files.move(secretFile.toPath(), note.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
      empty(note)
    } else {
      note.createNewFile()
    }
  }

  private fun empty(note: File) = RandomAccessFile(note, "rw").use { it.setLength(0) }

  private fun marker(reason: SessionEnd, generation: Long) = File(file.parentFile, "${file.name}.ended-$reason-$generation")

  private fun markers(reason: SessionEnd): List<File> =
    file.parentFile?.listFiles { _, name -> name.startsWith("${file.name}.ended-$reason-") }.orEmpty().toList()

  private fun endMarker(generation: Long): SessionEnd? = SessionEnd.entries.firstOrNull { marker(it, generation).exists() }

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
