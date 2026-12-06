package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.testing.ContractServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneOffset

/**
 * Typing end to end (Android search spec 6.1): the search engine against the recorded server, which answers only what a real server was
 * recorded answering. On the Lisbon page, `@anna` and Return, then `apple` and Return, through the typing model, the standard registry,
 * the catalogue's suggestions and the fuzzy rule, over the options the server answered; the search then asks exactly what the Flutter
 * app asked for Anna with an Apple camera there (`scope-place-filtered`), and nothing the recordings do not hold.
 */
class TypingEndToEndTest {
  @Test
  fun `typing a person and a camera searches what the recorded walk searched`() = runBlocking {
    val server = ContractServer.search { !it.startsWith("older-") && !it.startsWith("stock-") }
    server.start()
    val work = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      val core = SearchCore(SearchScope.Place("Lisbon"), LiveSearchServer(transport(server)), work, today = today, zone = ZoneOffset.UTC, timing = instant)
      val opened = withTimeout(10_000) { core.options.first { it.isSettled && it.failed.isEmpty() && it.people != null } }
      val capabilities = withTimeout(10_000) { core.capabilities.first { it != null } }

      val typing = TypingModel(work)
      var staged = core.state.value
      typing.change = { staged = it(staged) }
      fun context() = typing.context(OpenSearch(core.scope, staged), opened, capabilities)

      typing.type("@anna")
      assertEquals(listOf("people"), typing.sections(context()).map { it.id })
      assertEquals(true, typing.returnKey(context()))
      typing.type("apple")
      val filters = typing.sections(context()).first { it.id == "filters" }
      assertEquals(TypingEffect.AddFilter(SearchWidgetId.Camera, WidgetOption("Apple", WidgetText.Verbatim("Apple"), 1)), filters.items.single { it.isReturn }.primary)
      assertEquals(true, typing.returnKey(context()))
      assertEquals("", typing.text.value)

      core.update { staged }
      val filtered = withTimeout(10_000) { core.options.first { o -> o.forState == core.state.value && o.isSettled && o.failed.isEmpty() } }
      assertEquals(listOf("Anna"), staged.filters.people.map { it.name })
      assertEquals(CameraPick("Apple"), staged.filters.camera)
      assertEquals(1, filtered.total)
      assertEquals(emptyList<String>(), server.dispatcher.unmatched)
      core.close()
    } finally {
      work.cancel()
      server.stop()
    }
  }
}
