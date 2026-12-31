package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.AccountData
import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.api.SessionEndHook
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SessionStore
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.api.StoredSession
import de.opennoodle.gallery.core.api.UnfinishedEnd
import de.opennoodle.gallery.core.api.clears
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionManagerTest {
  private val alice = AccountKey(RemoteId(0, 1), "a")
  private val bob = AccountKey(RemoteId(0, 2), "b")
  private val secret = SessionSecret("https://photos.test/api", "token", SignedInUser("Alice", "alice@test.local"))
  private val events = mutableListOf<String>()

  private class MemoryStore(var value: StoredSession = StoredSession()) : SessionStore {
    override suspend fun load() = value
    var onSave: suspend () -> Unit = {}

    override suspend fun save(stored: StoredSession) {
      onSave()
      value = stored
    }

    var onDestroy: () -> Unit = {}

    override suspend fun destroySecret(reason: SessionEnd) {
      onDestroy()
      val account = (value.state as? SessionState.Active)?.session?.account
      val state = if (reason == SessionEnd.Expired && account != null) SessionState.Expired(account) else SessionState.SignedOut
      value = value.copy(state = state, secret = null, unfinished = account?.let { UnfinishedEnd(it, reason) } ?: value.unfinished)
    }
  }

  private val store = MemoryStore()
  private var hookError: Exception? = null
  private val failures = mutableListOf<Throwable>()

  private suspend fun TestScope.manager(
    hooks: List<SessionEndHook> = listOf(
      SessionEndHook { account, reason ->
        events += "wipe ${account.local} $reason"
        hookError?.let { throw it }
      },
      SessionEndHook { account, _ -> events += "second ${account.local}" },
    ),
  ) = SessionManager.restore(backgroundScope, store, hooks) { failures += it }

  @Test
  fun `signing in activates a session and every sign-in gets a higher generation`() = runTest {
    val sessions = manager()
    val first = sessions.signIn(alice, secret)
    assertEquals(SessionState.Active(first), sessions.state.value)
    sessions.signOut()
    assertEquals(SessionState.SignedOut, sessions.state.value)
    assertEquals(first.generation + 1, sessions.signIn(alice, secret).generation)
  }

  @Test
  fun `a generation is not reused after the process restarts`() = runTest {
    val first = manager().signIn(alice, secret)
    manager().also { assertEquals(SessionState.Active(first), it.state.value) }.signOut()
    assertTrue(manager().signIn(alice, secret).generation > first.generation)
  }

  @Test
  fun `work of the current session is committed`() = runTest {
    val sessions = manager()
    val session = sessions.signIn(alice, secret)
    assertEquals(Outcome.Committed, sessions.run(session, { 7 }) { events += "commit $it" })
    assertEquals(listOf("commit 7"), events)
  }

  @Test
  fun `work of an older generation never starts`() = runTest {
    val sessions = manager()
    val old = sessions.signIn(alice, secret)
    sessions.signIn(alice, secret)
    assertEquals(Outcome.Dropped, sessions.run(old, { events += "work" }) { events += "commit" })
    assertEquals(emptyList<String>(), events)
  }

  /** Its caller goes on: told that it was cancelled, it would end without a word. */
  @Test
  fun `work that signing in again to the same account stops is dropped`() = runTest {
    val sessions = manager()
    val session = sessions.signIn(alice, secret)
    val request = async { sessions.run(session, { awaitCancellation() }) { events += "commit" } }
    runCurrent()
    sessions.signIn(alice, secret)
    assertEquals(Outcome.Dropped, request.await())
    assertEquals(emptyList<String>(), events)
  }

  @Test
  fun `a result that arrives after sign-out is dropped, and wiping waits for the work to end`() = runTest {
    val sessions = manager()
    val session = sessions.signIn(alice, secret)
    val answer = CompletableDeferred<Int>()
    val request = async {
      sessions.run(
        session,
        {
          withContext(NonCancellable) { answer.await() }.also { events += "late answer" } // a call that cannot be cancelled
        },
      ) { events += "commit" }
    }
    runCurrent()
    val signOut = launch { sessions.signOut() }
    runCurrent()
    assertEquals(SessionState.SignedOut, sessions.state.value)
    assertEquals("not wiped while work runs", emptyList<String>(), events)
    answer.complete(1)
    signOut.join()
    assertEquals(Outcome.Dropped, request.await())
    assertEquals(listOf("late answer", "wipe a SignedOut", "second a"), events)
  }

  @Test
  fun `a commit that has started finishes before the wipe`() = runTest {
    val sessions = manager()
    val session = sessions.signIn(alice, secret)
    val disk = CompletableDeferred<Unit>()
    val request = async { sessions.run(session, { 1 }) { disk.await(); events += "committed" } }
    runCurrent()
    val signOut = launch { sessions.signOut() }
    runCurrent()
    disk.complete(Unit)
    signOut.join()
    request.join()
    assertEquals(listOf("committed", "wipe a SignedOut", "second a"), events)
  }

  @Test
  fun `work can sign out its own session`() = runTest {
    val sessions = manager()
    val session = sessions.signIn(alice, secret)
    assertEquals(Outcome.Dropped, sessions.run(session, { sessions.signOut() }) { events += "commit" })
    runCurrent()
    assertEquals(SessionState.SignedOut, sessions.state.value)
    assertEquals(listOf("wipe a SignedOut", "second a"), events)
  }

  @Test
  fun `a confirmed 401 expires the session and keeps its account`() = runTest {
    val sessions = manager()
    val session = sessions.signIn(alice, secret)
    sessions.onUnauthorized(session, fromVerifiedServer = true)
    assertEquals(SessionState.Expired(alice), sessions.state.value)
    assertEquals(listOf("wipe a Expired", "second a"), events)
    val again = sessions.signIn(alice, secret)
    assertEquals(alice, again.account)
    assertEquals("signing in again wipes nothing", 2, events.size)
  }

  @Test
  fun `a 401 from an unverified host changes nothing`() = runTest {
    val sessions = manager()
    val session = sessions.signIn(alice, secret)
    sessions.onUnauthorized(session, fromVerifiedServer = false)
    assertEquals(SessionState.Active(session), sessions.state.value)
  }

  @Test
  fun `a late 401 for an old token never ends a newer session`() = runTest {
    val sessions = manager()
    val old = sessions.signIn(alice, secret)
    val new = sessions.signIn(alice, secret)
    assertNotEquals(old, new)
    sessions.onUnauthorized(old, fromVerifiedServer = true)
    assertEquals(SessionState.Active(new), sessions.state.value)
  }

  @Test
  fun `another account replaces an active or an expired one, after clearing it`() = runTest {
    val sessions = manager()
    val session = sessions.signIn(alice, secret)
    sessions.signIn(bob, secret)
    assertEquals(listOf("wipe a Replaced", "second a"), events)
    events.clear()
    sessions.onUnauthorized((sessions.state.value as SessionState.Active).session, fromVerifiedServer = true)
    sessions.signIn(alice, secret).also { assertTrue(it.generation > session.generation) }
    assertEquals(listOf("wipe b Expired", "second b", "wipe b Replaced", "second b"), events)
  }

  @Test
  fun `running work is cancelled`() = runTest {
    val sessions = manager()
    val session = sessions.signIn(alice, secret)
    val request = async { sessions.run(session, { awaitCancellation() }) { events += "commit" } }
    runCurrent()
    sessions.signOut()
    assertEquals(Outcome.Dropped, request.await())
  }

  @Test
  fun `a failing hook does not stop the others, is reported, and blocks the next sign-in until it works`() = runTest {
    val sessions = manager()
    sessions.signIn(alice, secret)
    hookError = IllegalStateException("disk")
    sessions.signOut()
    assertEquals(listOf("wipe a SignedOut", "second a"), events)
    assertEquals(1, failures.size)
    try {
      sessions.signIn(bob, secret)
      fail("signed in over uncleared data")
    } catch (_: IllegalStateException) {
    }
    hookError = null
    sessions.signIn(bob, secret)
    assertEquals("wipe a SignedOut", events[events.size - 2])
  }

  @Test
  fun `a sign-out cut short by process death is finished at the next start`() = runTest {
    store.value = StoredSession(SessionState.SignedOut, 4, UnfinishedEnd(alice, SessionEnd.SignedOut))
    manager()
    assertEquals(listOf("wipe a SignedOut", "second a"), events)
    assertEquals(null, store.value.unfinished)
  }

  @Test
  fun `a result that arrives while the end is still being saved is dropped`() = runTest {
    val sessions = manager()
    val session = sessions.signIn(alice, secret)
    val answer = CompletableDeferred<Int>()
    val disk = CompletableDeferred<Unit>()
    val request = async { sessions.run(session, { answer.await() }) { events += "commit" } }
    runCurrent()
    store.onSave = { disk.await() }
    val signOut = launch { sessions.signOut() }
    runCurrent()
    answer.complete(1)
    assertEquals(Outcome.Dropped, request.await())
    disk.complete(Unit)
    signOut.join()
    assertEquals(listOf("wipe a SignedOut", "second a"), events)
  }

  @Test
  fun `work stops even when the end cannot be saved, and the next sign-in clears first`() = runTest {
    val sessions = manager()
    val session = sessions.signIn(alice, secret)
    val request = async { sessions.run(session, { awaitCancellation() }) { events += "commit" } }
    runCurrent()
    store.onSave = { throw IllegalStateException("disk full") }
    sessions.signOut()
    assertEquals(Outcome.Dropped, request.await())
    assertEquals(SessionState.SignedOut, sessions.state.value)
    assertTrue("said", failures.any { it.message == "disk full" })
    store.onSave = {}
    assertEquals("wiped", listOf("wipe a SignedOut", "second a"), events)
    sessions.signIn(bob, secret)
  }

  @Test
  fun `a sign-out that cannot be saved is not undone by the next start`() = runTest {
    val sessions = manager()
    sessions.signIn(alice, secret)
    store.onSave = { throw IllegalStateException("disk full") }
    sessions.signOut()
    store.onSave = {}
    events.clear()
    val again = manager()
    assertEquals(SessionState.SignedOut, again.state.value)
    assertEquals(null, again.active)
    assertEquals(listOf("wipe a SignedOut", "second a"), events)
  }

  @Test
  fun `a session without a secret that nothing explains was signed out`() = runTest {
    manager().signIn(alice, secret)
    store.value = store.value.copy(secret = null)
    assertEquals(SessionState.SignedOut, manager().state.value)
    assertEquals(listOf("wipe a SignedOut", "second a"), events)
  }

  @Test
  fun `a failed sign-in of the account that was there leaves it to be cleared before anyone else`() = runTest {
    for (expired in listOf(false, true)) {
      store.value = StoredSession()
      events.clear()
      val sessions = manager()
      val session = sessions.signIn(alice, secret)
      if (expired) sessions.onUnauthorized(session, fromVerifiedServer = true)
      store.onSave = { store.onSave = {}; throw IllegalStateException("no key") }
      try {
        sessions.signIn(alice, secret)
        fail("hidden")
      } catch (_: IllegalStateException) {
      }
      assertEquals("it waits", SessionState.Expired(alice), sessions.state.value)
      assertEquals(SessionState.Expired(alice), manager().state.value)
      assertTrue("$events", "wipe a Expired" in events)
      sessions.signIn(bob, secret)
      assertTrue("$events", "wipe a Replaced" in events)
      assertTrue("a generation is never reused", sessions.generation > session.generation + 1)
    }
  }

  @Test
  fun `a cancelled sign-in of the account that was there leaves it waiting`() = runTest {
    val sessions = manager()
    val session = sessions.signIn(alice, secret)
    sessions.onUnauthorized(session, fromVerifiedServer = true)
    val disk = CompletableDeferred<Unit>()
    store.onSave = { disk.await() }
    val attempt = launch { sessions.signIn(alice, secret) }
    runCurrent()
    attempt.cancelAndJoin()
    disk.complete(Unit)
    runCurrent()
    assertEquals(SessionState.Expired(alice), sessions.state.value)
    store.onSave = {}
    val late = launch { sessions.signIn(alice, secret) }
    store.onSave = { late.cancel(); store.onSave = {} }
    runCurrent()
    late.join()
    runCurrent()
    assertEquals(SessionState.Expired(alice), sessions.state.value)
  }

  @Test
  fun `a sign-in that came too late does not replace a session`() = runTest {
    val sessions = manager()
    val before = sessions.generation
    val session = sessions.signIn(bob, secret)
    try {
      sessions.signIn(alice, secret, after = before)
      fail("replaced")
    } catch (_: IllegalStateException) {
    }
    assertEquals(SessionState.Active(session), sessions.state.value)
    assertEquals(emptyList<String>(), events)
    sessions.signOut()
    sessions.signIn(alice, secret, after = sessions.generation)
  }

  /** The contract every [SessionEndHook] keeps. */
  @Test
  fun `no end clears what the user chose, nor what belongs to the device`() {
    val choices = setOf(AccountData.AlbumChoices, AccountData.DeviceAlbumLinks, AccountData.Journal)
    val device = setOf(AccountData.Hashes, AccountData.ServerAddress, AccountData.Headers, AccountData.Certificate)
    val always = setOf(
      AccountData.Token, AccountData.Cookies, AccountData.RemoteTables, AccountData.Pin, AccountData.WidgetCredentials, AccountData.Caches,
    )
    val switches = setOf(AccountData.EndpointSwitching, AccountData.BackupSwitch)
    assertEquals("all of them", AccountData.entries.toSet(), choices + device + always + switches)
    assertEquals(always + switches, SessionEnd.SignedOut.clears)
    assertEquals(always + switches, SessionEnd.Replaced.clears)
    assertEquals("backup waits for the same account", always, SessionEnd.Expired.clears)
  }

  @Test
  fun `a token that can neither be removed nor destroyed keeps the session, and says so`() = runTest {
    val sessions = manager()
    val session = sessions.signIn(alice, secret)
    store.onSave = { throw IllegalStateException("disk full") }
    store.onDestroy = { throw IllegalStateException("read-only") }
    try {
      sessions.signOut()
      fail("hidden")
    } catch (_: IllegalStateException) {
    }
    assertEquals(SessionState.Active(session), sessions.state.value)
    assertEquals(emptyList<String>(), events)
    assertEquals("it goes on", Outcome.Committed, sessions.run(session, { }) { })
    store.onSave = {}
    sessions.signOut()
    assertEquals(SessionState.SignedOut, sessions.state.value)
  }

  @Test
  fun `a cancelled sign-in never signs in, however far it got`() = runTest {
    val sessions = manager()
    val disk = CompletableDeferred<Unit>()
    store.onSave = { disk.await() }
    val attempt = launch { sessions.signIn(alice, secret) }
    runCurrent()
    attempt.cancelAndJoin()
    disk.complete(Unit)
    runCurrent()
    assertEquals(SessionState.SignedOut, sessions.state.value)
    assertEquals(null, store.value.secret)
    // Cancelled as the last step ran.
    store.onSave = {}
    val late = launch {
      try {
        sessions.signIn(alice, secret)
        fail("a cancelled caller was told of a session")
      } catch (e: CancellationException) {
        throw e
      }
    }
    store.onSave = { late.cancel(); store.onSave = {} }
    runCurrent()
    late.join()
    assertEquals(SessionState.SignedOut, sessions.state.value)
    assertEquals(null, store.value.secret)
  }

  @Test
  fun `a key store that fails while something is kept ends the session, a full disk does not`() = runTest {
    val sessions = manager()
    val session = sessions.signIn(alice, secret)
    store.onSave = { throw java.io.IOException("full") }
    assertEquals(false, sessions.update(session) { it.copy(verified = setOf("x")) })
    assertEquals(SessionState.Active(session), sessions.state.value)
    store.onSave = { store.onSave = {}; throw java.security.KeyStoreException("gone") }
    assertEquals(false, sessions.update(session) { it.copy(verified = setOf("x")) })
    assertEquals(SessionState.Expired(alice), sessions.state.value)
    assertEquals(listOf("wipe a Expired", "second a"), events)
  }

  @Test
  fun `a failure of the work reaches the caller while the session lives`() = runTest {
    val sessions = manager()
    val session: Session = sessions.signIn(alice, secret)
    try {
      sessions.run(session, { throw IllegalArgumentException("broken") }) { }
      fail("swallowed")
    } catch (e: IllegalArgumentException) {
      assertEquals("broken", e.message)
    }
    assertEquals("the session survives it", Outcome.Committed, sessions.run(session, { }) { })
  }

  @Test
  fun `the secret lives exactly as long as the session, across restarts`() = runTest {
    val sessions = manager()
    val session = sessions.signIn(alice, secret)
    assertEquals(secret, sessions.active?.secret)
    assertEquals(secret, manager().active?.secret)
    sessions.onUnauthorized(session, fromVerifiedServer = true)
    assertEquals(null, sessions.active)
    assertEquals(null, store.value.secret)
  }

  @Test
  fun `the secret of an older session cannot be changed`() = runTest {
    val sessions = manager()
    val old = sessions.signIn(alice, secret)
    val new = sessions.signIn(alice, secret)
    assertEquals(false, sessions.update(old) { it.copy(token = "old") })
    assertEquals(true, sessions.update(new) { it.copy(endpoint = "https://new.test/api") })
    assertEquals(secret.copy(endpoint = "https://new.test/api"), store.value.secret)
    assertEquals(store.value.secret, sessions.active?.secret)
  }

  @Test
  fun `a sign-in whose token cannot be kept leaves nobody signed in`() = runTest {
    val sessions = manager()
    store.onSave = { throw IllegalStateException("no key") }
    try {
      sessions.signIn(alice, secret)
      fail("hidden")
    } catch (e: IllegalStateException) {
      assertEquals("no key", e.message)
    }
    assertEquals(SessionState.SignedOut, sessions.state.value)
    assertEquals(null, sessions.active)
    assertEquals(Outcome.Dropped, sessions.run(Session(alice, 1), { events += "work" }) { })
  }

  @Test
  fun `a secret never shows in text`() {
    val stored = StoredSession(SessionState.Active(Session(alice, 1)), 1, secret = secret.copy(token = "t0ken"))
    assertTrue("$stored", "t0ken" !in "$stored" && "photos.test" !in "$stored")
  }
}
