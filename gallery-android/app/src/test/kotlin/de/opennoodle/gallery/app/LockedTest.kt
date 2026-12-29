package de.opennoodle.gallery.app

import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.locked.LiveLockedFolder
import de.opennoodle.gallery.core.rest.locked.OpenMark
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LockedTest {
  private object Sessions : SessionPort {
    override val state = MutableStateFlow<SessionState>(SessionState.Active(Session(AccountKey(RemoteId(1, 1), "here"), 1)))
    override suspend fun signIn(account: AccountKey, secret: SessionSecret) = error("")
    override suspend fun signOut() = error("")
    override suspend fun onUnauthorized(session: Session, fromVerifiedServer: Boolean) = error("")
    override suspend fun <T> run(session: Session, work: suspend () -> T, commit: suspend (T) -> Unit): Outcome {
      commit(work())
      return Outcome.Committed
    }
  }

  private object NoMark : OpenMark {
    override suspend fun isSet() = false
    override suspend fun set(open: Boolean) = Unit
  }

  @Test
  fun `out of sight it is closed, and a PIN that is on its way opens nothing`() = runTest {
    val answer = CompletableDeferred<Unit>()
    val asked = ArrayList<String>()
    val link = MutableStateFlow<ServerLink?>(ServerLink("https://photos.test", ServerState.Reachable))
    val folder = LiveLockedFolder(backgroundScope, Sessions, link, NoMark, { testScheduler.currentTime }) { _, request ->
      asked += request.path.last()
      if (request.path.last() == "unlock") answer.await()
      ""
    }
    val foreground = MutableStateFlow(true)
    var left = 0
    backgroundScope.launch { closeOutOfSight(folder, foreground) { left++ } }
    runCurrent()
    val opening = async { folder.open("123456") }
    runCurrent()
    foreground.value = false
    runCurrent()
    answer.complete(Unit)
    opening.await()
    runCurrent()
    assertFalse("nobody looks", folder.isOpen.value)
    assertEquals("and the server is told", listOf("unlock", "lock"), asked)
    assertEquals("its page was not open: the question stays", 0, left)

    foreground.value = true
    folder.open("123456")
    assertTrue(folder.isOpen.value)
    foreground.value = false
    runCurrent()
    assertFalse(folder.isOpen.value)
    assertEquals(1, left)
  }

  /** The folder with a screen: [interactive] is what Android knows, [screenOn] what it has told. */
  private class Screen(scope: TestScope, answer: CompletableDeferred<Unit> = CompletableDeferred(Unit)) {
    val folder = LiveLockedFolder(scope.backgroundScope, Sessions, MutableStateFlow(ServerLink("https://photos.test", ServerState.Reachable)), NoMark, { scope.testScheduler.currentTime }) { _, _ ->
      answer.await()
      ""
    }
    val screenOn = MutableStateFlow(true)
    var interactive = true
    var asked = 0
    val done = ArrayList<String>()

    init {
      scope.backgroundScope.launch { folder.isOpen.drop(1).collect { done += if (it) "opened" else "closed" } }
      scope.backgroundScope.launch {
        closeWithTheScreen(folder, screenOn, { interactive.also { asked++ } }, { done += if (it) "covered" else "uncovered" }) {
          delay(16)
          done += "drawn"
        }
      }
    }
  }

  @Test
  fun `the screen goes off, and it is covered before it closes, without waiting for Android to say so`() = runTest {
    val screen = Screen(this)
    screen.folder.open("123456")
    advanceTimeBy(5_000)
    assertEquals("while the screen is on nothing comes over it", listOf("opened"), screen.done)
    screen.interactive = false
    advanceTimeBy(200)
    assertEquals(listOf("opened", "covered", "drawn", "closed", "drawn", "uncovered"), screen.done)
    assertFalse(screen.folder.isOpen.value)
  }

  @Test
  fun `off and on again before anybody asked, it closes when Android says so`() = runTest {
    val screen = Screen(this)
    screen.folder.open("123456")
    advanceTimeBy(1_000)
    screen.screenOn.value = false
    runCurrent()
    screen.screenOn.value = true
    advanceTimeBy(200)
    assertEquals(listOf("opened", "covered", "drawn", "closed", "drawn", "uncovered"), screen.done)
  }

  @Test
  fun `closed, nothing is asked and nothing covered, and a PIN on its way opens nothing`() = runTest {
    val answer = CompletableDeferred<Unit>()
    val screen = Screen(this, answer)
    advanceTimeBy(5_000)
    assertEquals(0, screen.asked)
    val opening = async { screen.folder.open("123456") }
    runCurrent()
    screen.screenOn.value = false
    runCurrent()
    answer.complete(Unit)
    opening.await()
    advanceTimeBy(1_000)
    assertFalse(screen.folder.isOpen.value)
    assertFalse("covered" in screen.done)
  }
}
