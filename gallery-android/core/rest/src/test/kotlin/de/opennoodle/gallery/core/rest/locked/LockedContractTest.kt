package de.opennoodle.gallery.core.rest.locked

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.rest.ApiCaller
import de.opennoodle.gallery.core.rest.Recorded
import de.opennoodle.gallery.core.rest.Server
import de.opennoodle.gallery.core.rest.memories.mayShow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** What a current Gallery, one of 5.2 and stock Immich answered about PIN and elevation (`tools/record_locked.py`). */
@RunWith(Parameterized::class)
class LockedContractTest(private val server: String) {
  private val unsent = object : OpenMark {
    override suspend fun isSet() = false
    override suspend fun set(open: Boolean) = Unit
  }

  private fun recorded(vararg fixtures: String, block: suspend Recorded.(LiveLockedFolder, Server) -> Unit) = runBlocking {
    val recorded = Recorded(server, "locked")
    val contract = recorded.contract(*fixtures)
    Server(recorded.id("me")).use { world ->
      world.with(contract)
      val folder = LiveLockedFolder(world.scope, world.sessions, world.link, unsent, { 0 }) { session, request -> world.transport(session).execute(request) }
      withTimeout(20_000) { recorded.block(folder, world) }
      assertEquals("$server ${fixtures.toList()}", emptyList<String>(), contract.unmatched)
      assertEquals(server, fixtures.toSet(), contract.served.map { it.drop(4) }.toSet())
    }
  }

  @Test
  fun `whether there is a PIN`() {
    for ((fixture, has) in mapOf("status-no-pin" to false, "status-pin" to true, "status-changed" to true, "status-locked" to true, "status-reset" to false)) {
      recorded(*if (fixture == "status-changed") arrayOf(fixture, "lock") else arrayOf(fixture)) { folder, world ->
        assertEquals(fixture, PinFacts(has, hasPassword = true), folder.facts())
        // Elevated, and not by this process: it is ended.
        if (fixture == "status-changed") withTimeout(5_000) { while (world.web.requestCount < 2) kotlinx.coroutines.delay(5) }
      }
    }
  }

  @Test
  fun `a PIN is made, changed and taken away`() {
    recorded("setup") { folder, _ -> assertEquals(PinAnswer.Done, folder.create("123456")) }
    recorded("setup-again") { folder, _ -> assertEquals(PinAnswer.HasPin, folder.create("654321")) }
    recorded("change") { folder, _ -> assertEquals(PinAnswer.Done, folder.change("123456", "654321")) }
    recorded("change-wrong") { folder, _ -> assertEquals(PinAnswer.Wrong, folder.change("000000", "654321")) }
    recorded("change-no-pin") { folder, _ -> assertEquals(PinAnswer.NoPin, folder.change("123456", "654321")) }
    recorded("reset") { folder, _ -> assertEquals(PinAnswer.Done, folder.reset("password")) }
    recorded("reset-wrong") { folder, _ -> assertEquals(PinAnswer.Wrong, folder.reset("wrong")) }
    recorded("reset-no-pin") { folder, _ -> assertEquals(PinAnswer.NoPin, folder.reset("password")) }
  }

  @Test
  fun `it opens with the PIN and with no other, and locks`() {
    recorded("unlock", "lock") { folder, world ->
      assertEquals(PinAnswer.Done, folder.open("123456"))
      assertTrue(folder.isOpen.value)
      folder.close()
      withTimeout(5_000) { while (world.web.requestCount < 2) kotlinx.coroutines.delay(5) }
    }
    recorded("unlock-new-pin") { folder, _ -> assertEquals(PinAnswer.Done, folder.open("654321")) }
    recorded("unlock-old-pin") { folder, _ -> assertEquals(PinAnswer.Wrong, folder.open("123456")) }
    recorded("unlock-wrong") { folder, _ -> assertEquals("the twelfth time too", PinAnswer.Wrong, folder.open("000000")) }
    recorded("unlock-no-pin") { folder, _ -> assertEquals(PinAnswer.NoPin, folder.open("123456")) }
  }

  @Test
  fun `the server takes what is no PIN for a mistake, which is why it is not sent`() {
    for (fixture in listOf("unlock-short", "setup-short")) {
      val recorded = Recorded(server, "locked").contract(fixture)
      assertEquals(emptyList<String>(), recorded.served)
    }
    recorded("setup-short") { folder, _ -> assertEquals(PinAnswer.Failed(AppError.Validation("Validation failed")), folder.create("1234")) }
  }

  @Test
  fun `a closed photo is refused, and an open one is still not for a widget`() {
    recorded("closed-asset") { _, world -> assertEquals(false, mayShow(ApiCaller(world.transport(session(world))), id("a"))) }
    recorded("open-asset") { _, world -> assertEquals("the same session is elevated for all it asks", false, mayShow(ApiCaller(world.transport(session(world))), id("a"))) }
  }

  @Test
  fun `a 401 about elevation is no word about the session`() {
    recorded("closed-timeline") { _, world ->
      val request = de.opennoodle.gallery.core.http.ApiRequest("GET", listOf("timeline", "buckets"), listOf("visibility" to "locked"))
      assertEquals(AppError.Unauthorized, (runCatching { world.transport(session(world)).execute(request) }.exceptionOrNull() as AppException).error)
    }
  }

  private fun session(world: Server) = (world.sessions.state.value as de.opennoodle.gallery.core.model.SessionState.Active).session

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun servers() = listOf("gallery", "old", "immich")
  }
}
