package de.opennoodle.gallery.core.rest.locked

import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.http.ApiRequest
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
/** When the folder is open, and that the server hears that it is not. With a clock of its own. */
class LockedFolderTest {
  /** What a server of any version says, as it was recorded (`LockedContractTest`). */
  private inner class World(val test: TestScope, marked: Boolean = false, away: Boolean = false) {
    var pin: String? = "123456"
    var elevated = false
    val calls = ArrayList<String>()
    var marked = marked
    val link = MutableStateFlow<ServerLink?>(ServerLink("https://photos.test", if (away) ServerState.Unreachable else ServerState.Reachable))

    /** Instead of an answer. */
    var instead: (suspend (String) -> String?)? = null
    val me = RemoteId(1, 1)

    val session = MutableStateFlow<SessionState>(SessionState.Active(Session(AccountKey(me, "here"), 1)))

    private val sessions = object : SessionPort {
      override val state = this@World.session
      override suspend fun signIn(account: AccountKey, secret: SessionSecret) = error("")
      override suspend fun signOut() = error("")
      override suspend fun onUnauthorized(session: Session, fromVerifiedServer: Boolean) = error("")
      override suspend fun <T> run(session: Session, work: suspend () -> T, commit: suspend (T) -> Unit): Outcome {
        val result = work()
        if ((state.value as? SessionState.Active)?.session != session) return Outcome.Dropped
        commit(result)
        return Outcome.Committed
      }
    }

    private val mark = object : OpenMark {
      override suspend fun isSet() = this@World.marked
      override suspend fun set(open: Boolean) {
        this@World.marked = open
      }
    }

    fun refuse(message: String): Nothing = throw AppException(AppError.Validation(message))

    private suspend fun answer(session: Session, request: ApiRequest): String {
      val call = "${request.method} ${request.path.joinToString("/")}${request.body?.let { " $it" }.orEmpty()}"
      calls += call
      assertTrue("what is open is marked before the server is asked", request.path.last() != "unlock" || marked)
      instead?.invoke(call)?.let { return it }
      val said = Regex("\"pinCode\":\"(\\d+)\"").find(request.body.orEmpty())?.groupValues?.get(1)
      when ("${request.method} ${request.path.last()}") {
        "GET status" -> return """{"pinCode":${pin != null},"password":true,"isElevated":$elevated}"""
        "POST unlock" -> if (pin == null) refuse("User does not have a PIN code") else if (said != pin) refuse("Wrong PIN code") else elevated = true
        "POST lock" -> elevated = false
        "POST pin-code" -> if (pin != null) refuse("User already has a PIN code") else pin = said
        "PUT pin-code" -> if (said != pin) refuse("Wrong PIN code") else pin = Regex("\"newPinCode\":\"(\\d+)\"").find(request.body!!)!!.groupValues[1]
        "DELETE pin-code" -> if ("right" !in request.body!!) refuse("Wrong password") else {
          pin = null
          elevated = false
        }
      }
      return ""
    }

    val scope = test.backgroundScope
    val folder = LiveLockedFolder(scope, sessions, link, mark, { test.testScheduler.currentTime }, call = ::answer).also { test.runCurrent() }
    val isOpen get() = folder.isOpen.value
    fun at(call: String) = calls.count { it.startsWith(call) }
    fun away() {
      link.value = link.value!!.copy(state = ServerState.Unreachable)
    }

    fun back() {
      link.value = link.value!!.copy(state = ServerState.Reachable)
    }

    suspend fun opened() = apply {
      assertEquals(PinAnswer.Done, folder.open("123456"))
      assertTrue(isOpen)
    }
  }

  private fun world(marked: Boolean = false, away: Boolean = false, block: suspend World.() -> Unit) = runTest { World(this, marked, away).block() }
  private fun World.run() = test.runCurrent()
  private fun World.wait(time: kotlin.time.Duration) {
    test.advanceTimeBy(time)
    test.runCurrent()
  }

  // Opening

  @Test
  fun `it begins closed, and the PIN opens it`() = world {
    assertFalse(isOpen)
    assertEquals(PinFacts(hasPin = true, hasPassword = true), folder.facts())
    opened()
    assertTrue("the mark outlives the process", marked)
    assertEquals(1, at("POST auth/session/unlock"))
  }

  @Test
  fun `a wrong PIN opens nothing and leaves no mark, however often`() = world {
    repeat(20) { assertEquals(PinAnswer.Wrong, folder.open("000000")) }
    assertFalse(isOpen || marked)
    assertEquals("the server limits nothing, and neither does the app", 20, at("POST auth/session/unlock"))
    opened()
  }

  @Test
  fun `what is no PIN is not sent`() = world {
    for (text in listOf("", "12345", "1234567", "12345a", "١٢٣٤٥٦")) assertEquals(text, PinAnswer.Wrong, folder.open(text))
    assertEquals(0, calls.size)
  }

  @Test
  fun `a PIN that was reset elsewhere is not wrong, it is not there`() = world {
    pin = null
    assertEquals(PinAnswer.NoPin, folder.open("123456"))
    assertEquals(PinFacts(hasPin = false, hasPassword = true), folder.facts())
  }

  @Test
  fun `a server that limits tries is said to, and nothing is taken for wrong`() = world {
    instead = { refuse("Too many requests") }
    assertEquals(PinAnswer.Failed(AppError.Validation("Too many requests")), folder.open("123456"))
    assertFalse(isOpen)
  }

  @Test
  fun `a server without it is too old, and one that says nothing is away`() = world {
    instead = { "{}" }
    assertEquals(AppError.Unsupported, (runCatching { folder.facts() }.exceptionOrNull() as AppException).error)
    instead = { "[]" }
    assertEquals(AppError.Unreachable, (runCatching { folder.facts() }.exceptionOrNull() as AppException).error)
    instead = { throw AppException(AppError.Unsupported) }
    assertEquals(PinAnswer.Failed(AppError.Unsupported), folder.open("123456"))
  }

  @Test
  fun `nobody signed in, nothing opens`() = world {
    session.value = SessionState.SignedOut
    run()
    assertEquals(PinAnswer.Failed(AppError.Unauthorized), folder.open("123456"))
    assertEquals(0, calls.size)
  }

  @Test
  fun `an elevation the server still grants opens nothing here, and is ended`() = world {
    elevated = true
    folder.facts()
    run()
    assertFalse(isOpen)
    assertFalse(elevated)
  }

  // Closing

  @Test
  fun `closing is at once here, and the server is told`() = world {
    opened()
    folder.close()
    assertFalse("without waiting for anything", isOpen)
    run()
    assertFalse(elevated || marked)
    folder.close()
    run()
    assertEquals("once", 1, at("POST auth/session/lock"))
  }

  @Test
  fun `what was asked for before it was left does not open afterwards, and is taken back`() = world {
    val answer = CompletableDeferred<Unit>()
    instead = { call ->
      if ("unlock" in call) answer.await()
      null
    }
    val opening = test.async { folder.open("123456") }
    run()
    folder.close()
    answer.complete(Unit)
    assertEquals(PinAnswer.Done, opening.await())
    run()
    assertFalse(isOpen || elevated || marked)
  }

  @Test
  fun `a caller that goes while the server is asked takes nothing with it`() = world {
    val answer = CompletableDeferred<Unit>()
    instead = { call ->
      if ("unlock" in call) answer.await()
      null
    }
    val opening = test.launch { folder.open("123456") }
    run()
    opening.cancelAndJoin()
    folder.close()
    answer.complete(Unit)
    run()
    assertFalse(isOpen || elevated || marked)
  }

  @Test
  fun `an answer that was lost may have opened it, so it is locked`() = world {
    instead = { call ->
      if ("unlock" in call) {
        elevated = true
        throw AppException(AppError.Unreachable)
      }
      null
    }
    assertEquals(PinAnswer.Failed(AppError.Unreachable), folder.open("123456"))
    run()
    assertFalse(isOpen || elevated || marked)
  }

  @Test
  fun `a wrong try does not forget an elevation that has yet to be ended`() = world(marked = true, away = true) {
    elevated = true
    folder.open("000000")
    assertTrue(marked)
    back()
    run()
    assertFalse(elevated || marked)
  }

  @Test
  fun `without the server it closes, and the server hears of it when it is back`() = world {
    opened()
    away()
    run()
    assertFalse("closed, and not only said to be offline", isOpen)
    assertTrue("it may still think so", elevated && marked)
    back()
    run()
    assertFalse(elevated || marked)
  }

  @Test
  fun `a server that does not take the lock is told again`() = world {
    opened()
    var failing = 2
    instead = { call -> if ("session/lock" in call && failing-- > 0) throw AppException(AppError.Unreachable) else null }
    folder.close()
    run()
    assertTrue(elevated)
    wait(31.seconds)
    wait(31.seconds)
    assertFalse(elevated || marked)
    assertEquals(3, at("POST auth/session/lock"))
  }

  @Test
  fun `opened again before the server was told, it stays open`() = world {
    opened()
    instead = { call -> if ("session/lock" in call) throw AppException(AppError.Unreachable) else null }
    folder.close()
    run()
    instead = null
    opened()
    wait(2.minutes)
    assertTrue(isOpen && elevated && marked)
    folder.close()
    run()
    assertFalse("and is locked when it is left for good", elevated || marked)
  }

  @Test
  fun `after a death it is closed, and the elevation of the process before is ended`() = world(marked = true) {
    run()
    assertFalse(isOpen || marked)
    assertEquals(listOf("POST auth/session/lock"), calls)
  }

  @Test
  fun `a death without the server ends it once there is one`() = world(marked = true, away = true) {
    wait(2.minutes)
    assertTrue(marked)
    assertEquals(0, calls.size)
    back()
    run()
    assertFalse(marked)
  }

  @Test
  fun `the end of a session closes it, and another's is not open`() = world {
    opened()
    session.value = SessionState.Expired(AccountKey(me, "here"))
    run()
    assertFalse(isOpen)
    session.value = SessionState.Active(Session(AccountKey(RemoteId(2, 2), "there"), 2))
    run()
    assertFalse(isOpen)
  }

  // Time

  @Test
  fun `nobody touched it for a quarter of an hour`() = world {
    opened()
    wait(14.minutes)
    assertTrue(isOpen)
    folder.touched()
    wait(14.minutes)
    assertTrue(isOpen)
    wait(2.minutes)
    assertFalse(isOpen || elevated)
  }

  @Test
  fun `while it is used the server is asked often enough to keep it open`() = world {
    opened()
    repeat(60) {
      wait(1.minutes)
      folder.touched()
    }
    assertTrue(isOpen)
    assertTrue("within the five minutes in which a request prolongs it", at("GET auth/status") >= 1.hours / 5.minutes)
  }

  @Test
  fun `closed on the server, as by a reset elsewhere, it closes here`() = world {
    opened()
    elevated = false
    wait(5.minutes)
    assertFalse(isOpen)
  }

  @Test
  fun `a picture that could not be had asks the server whether it is still open`() = world {
    opened()
    folder.check()
    run()
    assertTrue(isOpen)
    elevated = false
    folder.check()
    run()
    assertFalse(isOpen)
    val before = calls.size
    folder.check()
    run()
    assertEquals("closed, there is nothing to ask", before, calls.size)
  }

  @Test
  fun `a question that is not answered closes nothing`() = world {
    opened()
    instead = { throw AppException(AppError.Bug(null)) }
    folder.check()
    run()
    assertTrue(isOpen)
  }

  // What was begun inside

  @Test
  fun `what was begun inside is finished before the server locks, if it does not take long`() = world {
    opened()
    val work = Job()
    folder.during(work)
    folder.close()
    run()
    assertFalse(isOpen)
    assertEquals(0, at("POST auth/session/lock"))
    work.complete()
    run()
    assertFalse(elevated)
  }

  @Test
  fun `and is not waited for longer`() = world {
    opened()
    folder.during(Job())
    folder.close()
    wait(11.seconds)
    assertFalse(elevated || marked)
  }

  // The PIN itself

  @Test
  fun `a PIN is made once`() = world {
    pin = null
    assertEquals(PinAnswer.Done, folder.create("654321"))
    assertEquals("654321", pin)
    assertFalse("making it opens nothing", isOpen)
    assertEquals(PinAnswer.HasPin, folder.create("111111"))
  }

  @Test
  fun `it is changed by whoever knows it, and stays open`() = world {
    opened()
    assertEquals(PinAnswer.Wrong, folder.change("000000", "654321"))
    assertEquals(PinAnswer.Done, folder.change("123456", "654321"))
    assertEquals("654321", pin)
    assertTrue(isOpen)
  }

  @Test
  fun `a reset takes the password, closes the folder and leaves nothing to lock`() = world {
    opened()
    assertEquals(PinAnswer.Wrong, folder.reset("wrong"))
    assertTrue(isOpen)
    assertEquals(PinAnswer.Done, folder.reset("right"))
    assertFalse(isOpen || marked)
    run()
    assertEquals(0, at("POST auth/session/lock"))
  }
}
