package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ServerListTest {
  private class Sessions : SessionPort {
    /** Commits are not cancelled with whoever began them. */
    var beforeCommit: suspend () -> Unit = { }
    val current = MutableStateFlow<SessionState>(SessionState.SignedOut)
    override val state: StateFlow<SessionState> = current
    override suspend fun signIn(account: AccountKey, secret: SessionSecret) = error("not here")
    override suspend fun signOut() = error("not here")
    override suspend fun onUnauthorized(session: Session, fromVerifiedServer: Boolean) = error("not here")
    override suspend fun <T> run(session: Session, work: suspend () -> T, commit: suspend (T) -> Unit): Outcome {
      val result = work()
      if ((current.value as? SessionState.Active)?.session != session) return Outcome.Dropped
      withContext(NonCancellable) {
        beforeCommit()
        commit(result)
      }
      return Outcome.Committed
    }
  }

  private class Cache : ServerCache {
    val stored = HashMap<Pair<AccountKey, String>, String>()

    /** A read of this account's waits for it. */
    var slow: Pair<AccountKey, CompletableDeferred<Unit>>? = null
    override suspend fun read(account: AccountKey, key: String): String? {
      slow?.takeIf { it.first == account }?.second?.await()
      return stored[account to key]
    }
    override suspend fun write(account: AccountKey, key: String, value: String) {
      stored[account to key] = value
    }

    override suspend fun clear(account: AccountKey) {
      stored.keys.removeAll { it.first == account }
    }
  }

  private val alice = AccountKey(RemoteId(1, 1), "a")
  private val bob = AccountKey(RemoteId(2, 2), "b")

  private inner class World(val scope: TestScope, val cache: Cache = Cache()) {
    val sessions = Sessions()
    val link = MutableStateFlow<ServerLink?>(ServerLink("https://x", ServerState.Reachable))
    var now = 1_000L
    var supported: Boolean? = true
    var answer: suspend () -> List<String> = { listOf("a") }
    var reads = 0
    val lists = ServerLists(scope.backgroundScope, sessions, link, cache, now = { now })

    fun list(key: String = "spaces", topics: Set<String> = setOf(key)) =
      lists.get(key, topics, ListSerializer(String.serializer()), { supported }) {
        reads++
        Page(answer())
      }

    fun visited() = lists.get("members", setOf("members"), ListSerializer(String.serializer()), eachVisit = true) {
      reads++
      Page(answer())
    }

    fun signIn(account: AccountKey = alice, generation: Long = 1) {
      sessions.current.value = SessionState.Active(Session(account, generation))
      scope.runCurrent()
    }

    fun <T> look(list: ServerList<T>): Job = scope.backgroundScope.launch { list.state.collect { } }.also { scope.runCurrent() }
  }

  private fun test(block: suspend World.() -> Unit) = runTest { World(this).block() }

  private suspend fun fails(error: AppError): Nothing = throw AppException(error)

  @Test
  fun `it is read when somebody looks, and not before`() = test {
    signIn()
    val list = list()
    scope.runCurrent()
    assertEquals(0, reads)
    assertNull(list.state.value.value)
    look(list)
    assertEquals(listOf("a"), list.state.value.value)
    assertEquals(1_000L, list.state.value.readAt)
    assertEquals(1, reads)
    look(list)
    assertEquals("what is known is not asked for again", 1, reads)
    assertSame(list, list())
  }

  @Test
  fun `what changed is read again at once by who looks, and by others when they look`() = test {
    signIn()
    val shown = list("spaces")
    val other = list("members", setOf("members", "spaces"))
    val apart = list("people")
    val job = look(shown)
    look(apart)
    assertEquals(2, reads)
    answer = { listOf("b") }
    lists.invalidate("spaces")
    scope.runCurrent()
    assertEquals(listOf("b"), shown.state.value.value)
    assertEquals(listOf("a"), apart.state.value.value)
    assertEquals(3, reads)
    look(other)
    assertEquals(4, reads)
    job.cancel()
    scope.runCurrent()
    lists.invalidate("spaces")
    scope.runCurrent()
    assertEquals("members is looked at, spaces is not", 5, reads)
    look(shown)
    assertEquals(6, reads)
  }

  @Test
  fun `one that others change is read with each visit, and is there meanwhile`() = test {
    signIn()
    val list = visited()
    val first = look(list)
    val second = look(list)
    assertEquals("while somebody looks it is one visit", 1, reads)
    first.cancel()
    second.cancel()
    scope.runCurrent()
    assertEquals(1, reads)
    val gate = CompletableDeferred<List<String>>()
    answer = { gate.await() }
    look(list)
    assertEquals(2, reads)
    assertEquals(listOf("a"), list.state.value.value)
    assertTrue(list.state.value.isRefreshing)
    gate.complete(listOf("b"))
    scope.runCurrent()
    assertEquals(listOf("b"), list.state.value.value)
  }

  @Test
  fun `a read that began before the change is done again`() = test {
    signIn()
    val first = CompletableDeferred<List<String>>()
    answer = { if (reads == 1) first.await() else listOf("after") }
    val list = list()
    look(list)
    assertTrue(list.state.value.isRefreshing)
    lists.invalidate("spaces")
    scope.runCurrent()
    assertEquals("one at a time", 1, reads)
    first.complete(listOf("before"))
    scope.runCurrent()
    assertEquals(2, reads)
    assertEquals(listOf("after"), list.state.value.value)
    assertFalse(list.state.value.isRefreshing)
  }

  @Test
  fun `a failure leaves what is there, and the server's return reads it`() = test {
    signIn()
    val list = list()
    look(list)
    answer = { fails(AppError.Unreachable) }
    now = 5_000
    assertEquals(AppError.Unreachable, list.refresh())
    assertEquals(listOf("a"), list.state.value.value)
    assertEquals("how old it is", 1_000L, list.state.value.readAt)
    assertEquals(AppError.Unreachable, list.state.value.error)
    assertFalse(list.state.value.isMissing)
    link.value = ServerLink("https://x", ServerState.Unreachable)
    scope.runCurrent()
    val before = reads
    assertEquals("nothing is sent", AppError.Unreachable, list.refresh())
    assertEquals(before, reads)
    answer = { listOf("back") }
    link.value = ServerLink("https://x", ServerState.Reachable)
    scope.runCurrent()
    assertEquals(listOf("back"), list.state.value.value)
    assertNull(list.state.value.error)
    assertEquals(5_000L, list.state.value.readAt)
  }

  @Test
  fun `without the server there is what was kept, and it is said when there is nothing`() = runTest {
    val cache = Cache()
    World(this, cache).apply {
      signIn()
      look(list())
    }
    World(this, cache).apply {
      now = 9_000
      link.value = ServerLink("https://x", ServerState.Unreachable)
      signIn()
      val list = list()
      look(list)
      assertEquals(0, reads)
      assertEquals(listOf("a"), list.state.value.value)
      assertEquals(1_000L, list.state.value.readAt)
      val other = list("members")
      look(other)
      assertTrue(other.state.value.isMissing)
    }
    World(this, cache).apply {
      signIn(bob)
      link.value = ServerLink("https://x", ServerState.Unreachable)
      scope.runCurrent()
      val list = list()
      look(list)
      assertNull("somebody else's", list.state.value.value)
    }
  }

  @Test
  fun `what was kept by another version, or broken, is nothing`() = runTest {
    for (broken in listOf("", "{", "[]", "{\"at\":1}", "{\"at\":1,\"value\":{\"a\":1}}")) {
      val cache = Cache()
      cache.stored[alice to "list:spaces"] = broken
      World(this, cache).apply {
        signIn()
        link.value = ServerLink("https://x", ServerState.Unreachable)
        scope.runCurrent()
        val list = list()
        look(list)
        assertNull(broken, list.state.value.value)
        assertEquals(AppError.Unreachable, list.state.value.error)
      }
    }
  }

  @Test
  fun `nothing of one account's outlives it, not even an answer on its way`() = test {
    signIn()
    val list = list()
    look(list)
    val late = CompletableDeferred<List<String>>()
    answer = { if (reads == 2) late.await() else listOf("bob's") }
    lists.invalidate("spaces")
    scope.runCurrent()
    signIn(bob, 2)
    assertEquals(listOf("bob's"), list.state.value.value)
    late.complete(listOf("alice's"))
    scope.runCurrent()
    assertEquals(listOf("bob's"), list.state.value.value)
    assertNull(list.state.value.error)
    assertFalse(list.state.value.isRefreshing)
    assertTrue(cache.stored.getValue(bob to "list:spaces").contains("bob's"))
    sessions.current.value = SessionState.SignedOut
    scope.runCurrent()
    assertNull(list.state.value.value)
    assertEquals(AppError.Unauthorized, list.refresh())
  }

  @Test
  fun `a sign-out hook forgets every list before the next account is there, whenever the lists hear of it`() = test {
    signIn()
    val list = list()
    look(list)
    assertEquals(listOf("a"), list.state.value.value)
    lists.forgetAll()
    assertNull(list.state.value.value)
    assertFalse(lists.isOf(alice))
    // The next account, before the lists have heard of it: a reader that follows it by itself gets nothing of the one before.
    answer = { listOf("bob's") }
    sessions.current.value = SessionState.Active(Session(bob, 2))
    assertNull(list.state.value.value)
    assertFalse(lists.isOf(bob))
    scope.runCurrent()
    assertTrue(lists.isOf(bob))
    assertEquals(listOf("bob's"), list.state.value.value)
    assertEquals(listOf("bob's"), lists.stateOf(list, bob).first().value)
  }

  @Test
  fun `the same account signed in again keeps what is shown`() = test {
    signIn()
    val list = list()
    look(list)
    signIn(alice, 2)
    assertEquals(listOf("a"), list.state.value.value)
  }

  @Test
  fun `what is gone, or not this viewer's any more, is not shown and not kept`() = runTest {
    for (error in listOf(AppError.Gone, AppError.Forbidden)) World(this).apply {
      signIn()
      val list = list()
      look(list)
      answer = { fails(error) }
      assertEquals(error, list.refresh())
      assertNull(list.state.value.value)
      assertTrue(list.state.value.isMissing)
      assertEquals("", cache.stored.getValue(alice to "list:spaces"))
    }
  }

  @Test
  fun `a server without it is never asked, until it turns out to have it`() = test {
    signIn()
    supported = false
    val list = list()
    look(list)
    assertEquals(0, reads)
    assertEquals(AppError.Unsupported, list.state.value.error)
    supported = true
    lists.reconsider()
    scope.runCurrent()
    assertEquals(listOf("a"), list.state.value.value)
    assertNull(list.state.value.error)
  }

  @Test
  fun `while nobody knows whether the server has it, nothing is said of it`() = test {
    signIn()
    supported = null
    val list = list()
    look(list)
    assertEquals(0, reads)
    assertNull(list.state.value.error)
    assertFalse(list.state.value.isMissing)
    assertEquals("asked all the same", AppError.Unreachable, list.refresh())
    supported = true
    lists.reconsider()
    scope.runCurrent()
    assertEquals(listOf("a"), list.state.value.value)
  }

  @Test
  fun `an answer that is written while the session ends is not the next one's`() = test {
    signIn()
    val list = list()
    look(list)
    val gate = CompletableDeferred<Unit>()
    sessions.beforeCommit = { gate.await() }
    lists.invalidate("spaces")
    scope.runCurrent()
    answer = { fails(AppError.Unreachable) }
    signIn(bob, 2)
    assertNull(list.state.value.value)
    gate.complete(Unit)
    scope.runCurrent()
    assertNull("alice's", list.state.value.value)
  }

  @Test
  fun `asking waits for the answer, however many ask, and works with nobody looking`() = test {
    signIn()
    val list = list()
    val gate = CompletableDeferred<Unit>()
    answer = {
      gate.await()
      listOf("$reads")
    }
    val asked = List(3) { scope.backgroundScope.async { list.refresh() } }
    scope.runCurrent()
    gate.complete(Unit)
    scope.runCurrent()
    assertTrue(asked.all { it.isCompleted && it.await() == null })
    assertTrue("$reads", reads <= 2)
    assertEquals(null, list.refresh())
    assertEquals(listOf("$reads"), list.state.value.value)
  }

  @Test
  fun `a bug of ours is said as one, and is no crash`() = test {
    signIn()
    val list = list()
    look(list)
    answer = { throw IllegalStateException("oh") }
    assertTrue(list.refresh() is AppError.Bug)
    answer = { listOf("again") }
    assertNull(list.refresh())
    assertEquals(listOf("again"), list.state.value.value)
  }

  // What the server has confirmed

  @Test
  fun `what was confirmed shows at once, is kept, and is then read again`() = test {
    signIn()
    val list = list()
    look(list)
    val gate = CompletableDeferred<List<String>>()
    answer = { gate.await() }
    now = 7_000
    list.patch { it + "mine" }
    scope.runCurrent()
    assertEquals(listOf("a", "mine"), list.state.value.value)
    assertEquals("as old as it was", 1_000L, list.state.value.readAt)
    assertTrue(cache.stored.getValue(alice to "list:spaces").contains("mine"))
    assertEquals(2, reads)
    gate.complete(listOf("a", "mine", "theirs"))
    scope.runCurrent()
    assertEquals(listOf("a", "mine", "theirs"), list.state.value.value)
  }

  @Test
  fun `a read that began before it takes nothing back, and is done again`() = test {
    signIn()
    val list = list()
    look(list)
    val before = CompletableDeferred<List<String>>()
    val after = CompletableDeferred<List<String>>()
    answer = { if (reads == 2) before.await() else after.await() }
    lists.invalidate("spaces")
    scope.runCurrent()
    val shown = ArrayList<List<String>?>()
    scope.backgroundScope.launch { list.state.collect { if (it.value != shown.lastOrNull()) shown += it.value } }
    scope.runCurrent()
    list.patch { it + "mine" }
    scope.runCurrent()
    before.complete(listOf("a"))
    scope.runCurrent()
    assertEquals(3, reads)
    assertEquals(listOf(listOf("a"), listOf("a", "mine")), shown)
    after.complete(listOf("a", "mine", "theirs"))
    scope.runCurrent()
    assertEquals(listOf("a", "mine", "theirs"), list.state.value.value)
  }

  @Test
  fun `it stays when it cannot be read again, over a restart too, and is nothing to a list that never was`() = runTest {
    val cache = Cache()
    World(this, cache).apply {
      signIn()
      val list = list()
      list.patch { it + "mine" }
      assertNull(list.state.value.value)
      look(list)
      assertEquals(listOf("a"), list.state.value.value)
      answer = { fails(AppError.Unreachable) }
      list.patch { it + "mine" }
      scope.runCurrent()
      assertEquals(listOf("a", "mine"), list.state.value.value)
      assertEquals(AppError.Unreachable, list.state.value.error)
      assertEquals(listOf("a", "mine"), list.state.value.value)
    }
    World(this, cache).apply {
      link.value = ServerLink("https://x", ServerState.Unreachable)
      signIn()
      val list = list()
      list.patch { it + "again" }
      assertEquals("from what was kept", listOf("a", "mine", "again"), list.state.value.value)
    }
  }

  @Test
  fun `nobody signed in has nothing to patch`() = test {
    val list = list()
    list.patch { it + "x" }
    assertNull(list.state.value.value)
    assertTrue(cache.stored.isEmpty())
  }

  // Pages

  private fun World.paged(pages: List<List<String>>, atOnce: (suspend () -> Unit)? = null) = lists.get(
    "activity", setOf("activity"), ListSerializer(String.serializer()),
    more = { _, before ->
      atOnce?.invoke()
      val next = pages.indexOfFirst { it.first() !in before }
      Page(before + pages[next], next < pages.lastIndex)
    },
  ) {
    reads++
    Page(pages[0], pages.size > 1)
  }

  @Test
  fun `pages follow each other, and reading again begins with the first`() = test {
    signIn()
    val list = paged(listOf(listOf("a", "b"), listOf("c"), listOf("d")))
    look(list)
    assertTrue(list.state.value.hasMore)
    assertNull(list.loadMore())
    assertEquals(listOf("a", "b", "c"), list.state.value.value)
    assertNull(list.loadMore())
    assertEquals(listOf("a", "b", "c", "d"), list.state.value.value)
    assertFalse(list.state.value.hasMore)
    assertNull("there is none", list.loadMore())
    assertEquals(listOf("a", "b", "c", "d"), list.state.value.value)
    list.refresh()
    assertEquals(listOf("a", "b"), list.state.value.value)
  }

  @Test
  fun `a page of what is not there any more is dropped`() = test {
    signIn()
    val gate = CompletableDeferred<Unit>()
    val list = paged(listOf(listOf("a"), listOf("b"))) { gate.await() }
    look(list)
    val more = scope.backgroundScope.async { list.loadMore() }
    scope.runCurrent()
    lists.invalidate("activity")
    scope.runCurrent()
    gate.complete(Unit)
    scope.runCurrent()
    more.await()
    assertEquals(listOf("a"), list.state.value.value)
    assertFalse(list.state.value.isRefreshing)
    assertTrue(list.state.value.hasMore)
  }

  @Test
  fun `a page that fails leaves those there are, and can be asked for again`() = test {
    signIn()
    var broken = true
    val list = paged(listOf(listOf("a"), listOf("b"))) { if (broken) fails(AppError.Unreachable) }
    look(list)
    assertEquals(AppError.Unreachable, list.loadMore())
    assertEquals(listOf("a"), list.state.value.value)
    assertTrue(list.state.value.hasMore)
    broken = false
    assertNull(list.loadMore())
    assertEquals(listOf("a", "b"), list.state.value.value)
  }

  @Test
  fun `a page that comes does not make up for a read that failed`() = test {
    signIn()
    var broken = false
    val list = lists.get(
      "activity", setOf("activity"), ListSerializer(String.serializer()), more = { _, before -> Page(before + "b") },
    ) {
      reads++
      if (broken) fails(AppError.Unreachable)
      Page(listOf("a"), true)
    }
    look(list)
    broken = true
    list.refresh()
    assertNull(list.loadMore())
    broken = false
    val before = reads
    lists.reconsider()
    scope.runCurrent()
    assertEquals(before + 1, reads)
    assertEquals(listOf("a"), list.state.value.value)
  }

  // Another account signs in while one's request is on its way

  @Test
  fun `a page refused to the account before is not the next one's to lose`() = test {
    signIn()
    val gate = CompletableDeferred<Unit>()
    val list = paged(listOf(listOf("a"), listOf("b"))) { gate.await(); fails(AppError.Forbidden) }
    look(list)
    val more = scope.backgroundScope.async { list.loadMore() }
    scope.runCurrent()
    signIn(bob, 2)
    assertEquals(listOf("a"), list.state.value.value)
    gate.complete(Unit)
    scope.runCurrent()
    assertEquals(AppError.Forbidden, more.await())
    assertEquals("bob's", listOf("a"), list.state.value.value)
    assertNull(list.state.value.error)
    assertTrue(cache.stored.getValue(bob to "list:activity").contains("a"))
  }

  @Test
  fun `a page that failed for the account before says nothing to the next one`() = test {
    signIn()
    val gate = CompletableDeferred<Unit>()
    val list = paged(listOf(listOf("a"), listOf("b"))) { gate.await(); fails(AppError.Unreachable) }
    look(list)
    val more = scope.backgroundScope.async { list.loadMore() }
    scope.runCurrent()
    assertTrue(list.state.value.isRefreshing)
    signIn(bob, 2)
    gate.complete(Unit)
    scope.runCurrent()
    assertEquals(AppError.Unreachable, more.await())
    assertEquals(listOf("a"), list.state.value.value)
    assertNull("bob's", list.state.value.error)
    assertFalse(list.state.value.isRefreshing)
  }

  @Test
  fun `a change confirmed to the account before is not shown to the next one`() = test {
    signIn()
    val list = list()
    val gate = CompletableDeferred<Unit>()
    cache.slow = alice to gate
    val patch = scope.backgroundScope.launch { list.patch { it + "alice's" } }
    scope.runCurrent()
    answer = { listOf("bob's") }
    signIn(bob, 2)
    look(list)
    assertEquals(listOf("bob's"), list.state.value.value)
    gate.complete(Unit)
    scope.runCurrent()
    patch.join()
    assertEquals(listOf("bob's"), list.state.value.value)
    assertFalse(cache.stored.getValue(bob to "list:spaces").contains("alice's"))
    assertFalse("bob's list kept as alice's", cache.stored[alice to "list:spaces"].orEmpty().contains("bob's"))
  }
}
