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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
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
}
