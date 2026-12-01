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
  private val secret = SessionSecret("https://photos.test/api", "t0ken", SignedInUser("Alice", "alice@test.local"), "home")

  private fun store(now: Long = 0) = FileSessionStore(file, cipher, log, now = { now })

  private suspend fun active(generation: Long = 3): StoredSession {
    val session = Session(store().accountOf(alice), generation)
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
    val account = store().accountOf(alice)
    val ended = StoredSession(SessionState.SignedOut, 3, UnfinishedEnd(account, SessionEnd.SignedOut))
    active()
    store().save(ended)
    assertEquals(ended, store().load())
    assertFalse("sealed\":\"" in file.readText())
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
    file.writeText(file.readText().replace(Regex("(\"sealed\":\")(.)")) { it.groupValues[1] + if (it.groupValues[2] == "A") "B" else "A" })
    assertTrue(store().load().state is SessionState.Expired)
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

  @Test
  fun `the same user gets the same account again after signing out, another user another`() = runTest {
    val first = store().accountOf(alice)
    active()
    store().save(StoredSession(lastGeneration = 3))
    assertEquals(first, store().accountOf(alice))
    val bob = store().accountOf(RemoteId(3, 4))
    assertEquals(AccountKey(RemoteId(3, 4), bob.local), bob)
    assertNotEquals(first.local, bob.local)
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
}
