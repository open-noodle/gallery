package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.api.SessionEndHook
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.api.StoredSession
import de.opennoodle.gallery.core.api.UnfinishedEnd
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Session and secrets on disk (spec 4.6). */
class FileSessionStoreTest {
  @get:Rule val folder = TemporaryFolder()

  private val cipher = MemoryCipher()
  private val file by lazy { File(folder.root, "state/session.json") }
  private val log by lazy { FileLog({ File(folder.root, "log") }, Redactor()) }
  private val alice = RemoteId(1, 2)
  private val secret = SessionSecret("https://photos.test/api", "t0ken", SignedInUser("Alice", "alice@test.local"), setOf("https://photos.test:443"), setOf("https://photos.test:443"))

  private val secretFile by lazy { File(folder.root, "state/session.json.secret") }

  private fun store(now: Long = 0) = FileSessionStore(file, cipher, log, now = { now })

  private suspend fun active(generation: Long = 3): StoredSession {
    val session = Session(AccountKey(alice, "local-a"), generation)
    return StoredSession(SessionState.Active(session), generation, secret = secret).also { store().save(it) }
  }

  @Test
  fun `nothing stored is signed out`() = runTest {
    assertEquals(StoredSession(), store().load())
  }

  @Test
  fun `a session comes back after a restart, and its secret is not readable in the file`() = runTest {
    val stored = active()
    assertEquals(stored, store().load())
    val text = folder.root.walk().filter { it.isFile }.joinToString { it.readText() }
    for (word in listOf("t0ken", "photos.test", "alice@test")) assertFalse(word, word in text)
  }

  @Test
  fun `an end that is not finished comes back, without the secret`() = runTest {
    val account = AccountKey(alice, "local-a")
    val ended = StoredSession(SessionState.SignedOut, 3, UnfinishedEnd(account, SessionEnd.SignedOut))
    active()
    store().save(ended)
    assertEquals(ended, store().load())
    assertFalse(secretFile.exists())
  }

  @Test
  fun `a token that cannot be read ends the session as a 401 does, with its hooks`() = runTest {
    val stored = active()
    cipher.lost = true
    val account = (stored.state as SessionState.Active).session.account
    assertEquals(StoredSession(SessionState.Expired(account), 3, UnfinishedEnd(account, SessionEnd.Expired)), store().load())
    val ended = mutableListOf<String>()
    val sessions = SessionManager.restore(backgroundScope, store(), listOf(SessionEndHook { of, why -> ended += "$of $why" })) { throw it }
    assertEquals(SessionState.Expired(account), sessions.state.value)
    assertEquals(listOf("$account Expired"), ended)
    cipher.lost = false
    assertEquals("and it stays ended", SessionState.Expired(account), store().load().state)
    assertNull(store().load().unfinished)
  }

  @Test
  fun `a token that was tampered with is not read`() = runTest {
    active()
    secretFile.writeBytes(secretFile.readBytes().also { it[it.size - 1] = (it.last() + 1).toByte() })
    assertNull(store().load().secret)
  }

  @Test
  fun `a key that cannot be used fails the save and keeps what was there`() = runTest {
    val stored = active()
    cipher.lost = true
    try {
      store().save(stored.copy(lastGeneration = 9))
      fail("hidden")
    } catch (_: IllegalStateException) {
    }
    cipher.lost = false
    assertEquals(stored, store().load())
  }

  @Test
  fun `an unreadable file is signed out, with a generation above every earlier one`() = runTest {
    active(generation = 40)
    file.writeText("{")
    assertEquals(StoredSession(lastGeneration = 1_700_000_000_000), store(now = 1_700_000_000_000).load())
  }

  private suspend fun account(user: RemoteId, server: String, vararg before: String) = store().lookUp(user, server, before.toList()).account

  @Test
  fun `the same user gets the same account again after signing out, another user another`() = runTest {
    val first = store().newAccount(alice)
    assertNull("not before it is linked", account(alice, HERE))
    store().link(first, HERE)
    active()
    store().save(StoredSession(lastGeneration = 3))
    assertEquals(first, account(alice, HERE))
    val bob = RemoteId(3, 4)
    assertNull(account(bob, HERE))
    assertNull("nor does bob have had one", store().lookUp(bob, HERE, emptyList()).last)
    assertNotEquals(first.local, store().newAccount(bob).local)
  }

  @Test
  fun `the same user at an unknown address is nobody yet, and the account they last had is known`() = runTest {
    val here = store().newAccount(alice).also { store().link(it, HERE) }
    val there = store().newAccount(alice).also { store().link(it, "https://elsewhere.test:443") }
    assertNull("another port is another server", account(alice, "https://photos.test:8443"))
    assertEquals(there, store().lookUp(alice, "https://new.test:443", emptyList()).last)
    store().link(here, HERE)
    assertEquals(here, store().lookUp(alice, "https://new.test:443", emptyList()).last)
    assertFalse("in clear", "photos.test" in file.readText())
  }

  @Test
  fun `an exact address decides before what it was without https, and belongs to one account`() = runTest {
    val x = store().newAccount(alice).also { store().link(it, "http://x.test:80") }
    val y = store().newAccount(alice).also { store().link(it, "https://y.test:443") }
    assertEquals("by its past", x, account(alice, "https://x.test:443", "http://x.test:80"))
    store().link(y, "https://x.test:443")
    repeat(3) { assertEquals("stable", y, account(alice, "https://x.test:443", "http://x.test:80")) }
    store().link(x, "https://x.test:443")
    assertEquals("moved, not shared", x, account(alice, "https://x.test:443"))
    assertEquals(y, account(alice, "https://y.test:443"))
    assertEquals("a new link of one user takes nothing of another's", x, RemoteId(3, 4).let { bob ->
      store().link(store().newAccount(bob), "https://x.test:443")
      account(alice, "https://x.test:443")
    })
  }

  @Test
  fun `a secret is never taken for another session's`() = runTest {
    val stored = active(generation = 3)
    val kept = secretFile.readBytes()
    val session = (stored.state as SessionState.Active).session
    store().save(StoredSession(SessionState.Active(session.copy(generation = 4)), 4, secret = secret.copy(token = "newer")))
    secretFile.writeBytes(kept)
    assertNull(store().load().secret)
  }

  private suspend fun restarted(): Pair<SessionState, SessionEnd?> = store().load().let { it.state to it.unfinished?.reason }

  @Test
  fun `a process that dies at any step of an end still restarts with that end`() = runTest {
    for (reason in SessionEnd.entries) {
      val expected = if (reason == SessionEnd.Expired) SessionState.Expired(AccountKey(alice, "local-a")) else SessionState.SignedOut
      val stored = active()
      val state = file.readBytes()
      store().save(stored.copy(state = expected, unfinished = UnfinishedEnd(AccountKey(alice, "local-a"), reason), secret = null))
      assertEquals(expected to reason, restarted())
      assertEquals("no note is left", 1, file.parentFile.listFiles()!!.size)
      // Died before the state was written.
      active()
      store().destroySecret(reason)
      assertTrue(file.readBytes().contentEquals(state))
      assertEquals("nothing of the token", 0L, file.parentFile.listFiles()!!.filter { "ended" in it.name }.sumOf { it.length() })
      assertEquals(expected to reason, restarted())
      assertNull(store().load().secret)
      file.parentFile.deleteRecursively()
    }
  }

  @Test
  fun `died between the note and emptying it, the token is gone at the next start`() = runTest {
    active()
    val note = File(file.parentFile, "session.json.ended-SignedOut-3")
    assertTrue(secretFile.renameTo(note))
    assertEquals(SessionState.SignedOut to SessionEnd.SignedOut, restarted())
    assertEquals(0, note.length())
  }

  @Test
  fun `a missing secret is signed out, one that cannot be read is like a 401`() = runTest {
    active()
    secretFile.delete()
    assertEquals(SessionState.SignedOut to SessionEnd.SignedOut, restarted())
    active()
    cipher.lost = true
    assertEquals(SessionState.Expired(AccountKey(alice, "local-a")) to SessionEnd.Expired, restarted())
  }

  @Test
  fun `the note of an old session ends no newer one, and goes with the next save`() = runTest {
    active(generation = 3)
    store().destroySecret(SessionEnd.SignedOut)
    val newer = active(generation = 4)
    assertEquals(newer, store().load())
    assertEquals(listOf("session.json", "session.json.secret"), file.parentFile.listFiles()!!.map { it.name }.sorted())
  }

  @Test
  fun `a session that expired can be signed out where nothing can be written`() = runTest {
    val account = AccountKey(alice, "local-a")
    store().save(StoredSession(SessionState.Expired(account), 3))
    store().destroySecret(SessionEnd.SignedOut)
    assertEquals(SessionState.SignedOut to SessionEnd.SignedOut, restarted())
  }

  @Test
  fun `the secret can be destroyed where nothing can be written`() = runTest {
    val account = AccountKey(alice, "local-a")
    for ((state, reason) in listOf(SessionState.SignedOut to SessionEnd.SignedOut, SessionState.Expired(account) to SessionEnd.Expired)) {
      active()
      val blocker = File(file.parentFile, "session.json.new").apply { mkdirs() }
      File(blocker, "x").writeText("x")
      try {
        store().save(StoredSession(state, 3, UnfinishedEnd(account, reason)))
        fail("hidden")
      } catch (_: Exception) {
      }
      assertFalse("gone even so", secretFile.exists())
      assertEquals(state to reason, restarted())
      file.parentFile.deleteRecursively()
    }
  }

  @Test
  fun `a crash while writing leaves the old content`() = runTest {
    val stored = active()
    File(file.parentFile, "session.json.new").writeText("half of something longer than what comes next".repeat(50))
    assertEquals(stored, store().load())
    store().save(stored.copy(lastGeneration = 8))
    assertEquals(8, store().load().lastGeneration)
  }

  @Test
  fun `a sealed file that cannot be read counts as not there`() {
    val problems = mutableListOf<Throwable>()
    val sealed = SealedFile(File(folder.root, "x"), cipher, String.serializer()) { problems += it }
    assertNull(sealed.read())
    sealed.write("value")
    assertEquals("value", sealed.read())
    cipher.lost = true
    assertNull(sealed.read())
    cipher.lost = false
    File(folder.root, "x").writeBytes(cipher.seal("{\"secret\":1}".encodeToByteArray()))
    assertNull(sealed.read())
    assertEquals(2, problems.size)
    assertFalse("${problems[1]}", "secret" in "${problems[1]}")
  }

  private companion object {
    const val HERE = "https://photos.test:443"
  }
}
