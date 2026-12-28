package de.opennoodle.gallery.core.rest.memories

import de.opennoodle.gallery.core.api.MemoryKind
import de.opennoodle.gallery.core.api.ServerMemory
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.Server
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import java.util.UUID

/** `memory_api_repository_test.dart`. */
class LiveMemoryListsTest {
  private val me = RemoteId(1, 1)
  private var today: LocalDate = LocalDate.of(2026, 1, 5)
  private var capabilities = Capabilities(setOf(Capability.Memories), loaded = true)

  private fun uuid(name: String) = UUID.nameUUIDFromBytes(name.toByteArray()).toString()
  private fun id(name: String) = RemoteId.parse(uuid(name))!!

  private fun photo(name: String, more: String = "") = """{"id":"${uuid(name)}","ownerId":"${uuid("ben")}","type":"IMAGE","originalFileName":"$name.jpg"$more}"""

  private fun memory(name: String, vararg photos: String = arrayOf(photo("of $name")), more: String = ""): String =
    """{"id":"${uuid(name)}","ownerId":"${uuid("ben")}","type":"on_this_day","data":{"year":2019},"memoryAt":"2019-08-17T00:00:00.000Z","isSaved":false,"assets":[${photos.joinToString(",")}]$more}"""

  private fun answering(answer: (String) -> Pair<Int, String>, block: suspend (Server, LiveMemoryLists) -> Unit) = runBlocking {
    Server(me).use { server ->
      server.answering(answer)
      withTimeout(20_000) { block(server, LiveMemoryLists(server.lists, server.sessions, { capabilities }, { today }, server.transport)) }
    }
  }

  private fun lane(vararg memories: String): List<ServerMemory> {
    lateinit var found: List<ServerMemory>
    answering({ 200 to memories.joinToString(",", "[", "]") }) { _, lists ->
      assertNull(lists.lane.refresh())
      found = lists.lane.state.value.value!!.memories
    }
    return found
  }

  private fun failing(code: Int, body: String): AppError? {
    var error: AppError? = null
    answering({ code to body }) { _, lists ->
      error = lists.lane.refresh()
      assertNull(lists.lane.state.value.value)
    }
    return error
  }

  @Test
  fun `a memory is changed where the server takes it, and only what is given`() {
    answering({ 200 to memory("one") }) { server, lists ->
      assertNull(lists.change(id("one"), isSaved = true))
      assertNull(lists.change(id("one"), seenAt = Instant.parse("2026-01-05T08:00:00.123456Z")))
      assertEquals(listOf("""{"isSaved":true}""", """{"seenAt":"2026-01-05T08:00:00.123Z"}""").map { "PATCH /memories/${uuid("one")} $it" }, server.calls.toList())
      server.sessions.signOut()
      assertEquals(AppError.Unauthorized, lists.change(id("one"), isSaved = true))
    }
    answering({ 503 to "" }) { _, lists -> assertNotNull(lists.change(id("one"), isSaved = true)) }
  }

  @Test
  fun `whether it was opened is read, and is nothing where an older server does not say`() {
    assertEquals(listOf(1_767_600_000_000, null), lane(memory("one", more = ""","seenAt":"2026-01-05T08:00:00.000Z""""), memory("two")).map { it.seenAt })
  }

  // The lane

  @Test
  fun `the lane is asked for by the day alone, in digits whatever the language`() {
    val before = Locale.getDefault()
    try {
      Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"))
      answering({ 200 to "[]" }) { server, lists ->
        lists.lane.refresh()
        today = LocalDate.of(2026, 12, 31)
        lists.lane.refresh()
        assertEquals(listOf("GET /memories?for=2026-01-05", "GET /memories?for=2026-12-31"), server.calls.toList())
        assertEquals("what it says is of the day it was asked on", today.toEpochDay(), lists.lane.state.value.value!!.day)
      }
    } finally {
      Locale.setDefault(before)
    }
  }

  @Test
  fun `a memory of somebody else's photos is kept, with what a card and the player show`() {
    val found = lane(
      memory(
        "shared",
        photo("a", ""","fileCreatedAt":"2019-08-17T09:00:00.000Z","localDateTime":"2019-08-17T11:00:00.000Z","width":4000,"height":3000,"thumbhash":"1QcSHQRnh493V4dIh4eXh1h4kJUI","isFavorite":true,"isEdited":true,"exifInfo":{"city":"Lisbon"}"""),
        """{"id":"${uuid("v")}","ownerId":"${uuid("ben")}","type":"VIDEO","duration":4200}""",
        """{"id":"${uuid("m")}","ownerId":"${uuid("ben")}","type":"IMAGE","duration":"0:00:02.500000","livePhotoVideoId":"${uuid("clip")}"}""",
        more = ""","showAt":"2026-01-05T00:00:00.000Z","hideAt":"2026-01-05T23:59:59.999Z"""",
      ),
    ).single()
    assertEquals(id("shared") to id("ben"), found.id to found.owner)
    assertEquals(LocalDate.of(2019, 8, 17).toEpochDay() * 86_400_000L, found.memoryAt)
    assertEquals(86_399_999L, found.hideAt!! - found.showAt!!)
    val (a, v, m) = found.photos
    assertEquals(listOf(4000, 3000), listOf(a.width, a.height))
    assertEquals("a.jpg" to "Lisbon", a.name to a.city)
    assertTrue(a.isFavorite && a.isEdited && !a.isVideo)
    assertEquals(7_200_000L, a.localDateTime!! - a.createdAt)
    assertEquals(21, a.details().thumbHash!!.size)
    assertEquals(true to 4200L, v.isVideo to v.durationMs)
    assertEquals(id("clip") to 2500L, m.motionVideo to m.durationMs)
    assertTrue(m.details().isMotion && !m.details().isAnimated)
  }

  @Test
  fun `the facts of every kind are read, and an unknown kind is shown all the same`() {
    fun of(type: String, data: String) = lane("""{"id":"${uuid("x")}","ownerId":"${uuid("ben")}","type":"$type","data":$data,"assets":[${photo("a")}]}""").single().facts
    val rule = of("rule", """{"ruleId":"pets","title":"Your pets","context":{"city":"Rome","count":12,"year":2023.0,"nested":{"a":1},"none":null}}""")
    assertEquals(listOf(MemoryKind.Rule, "pets", "Your pets"), listOf(rule.kind, rule.rule, rule.title))
    assertEquals(mapOf("city" to "Rome"), rule.texts)
    assertEquals(mapOf("count" to 12, "year" to 2023), rule.numbers)
    val birthday = of("birthday", """{"personId":"p","personName":"Alice","year":1990}""")
    assertEquals(listOf(MemoryKind.Birthday, "Alice", 1990), listOf(birthday.kind, birthday.personName, birthday.year))
    assertEquals(MemoryKind.Other, of("of_next_year", "{}").kind)
    assertEquals(null, of("on_this_day", """{"year":"2019"}""").year)
  }

  @Test
  fun `the order is the server's`() = assertEquals(
    listOf("newest", "middle", "oldest").map(::id), lane(memory("newest"), memory("middle"), memory("oldest")).map { it.id },
  )

  @Test
  fun `a memory without a photo that may be shown is none`() = assertEquals(
    listOf(id("full")),
    lane(
      memory("empty", *emptyArray<String>()), memory("locked", photo("l", ""","visibility":"locked"""")), memory("hidden", photo("h", ""","visibility":"hidden"""")),
      memory("trashed", photo("t", ""","isTrashed":true""")), memory("nameless", """{"type":"IMAGE"}"""), memory("full"),
    ).map { it.id },
  )

  @Test
  fun `none is an answer, and text is what it is whatever the header says`() {
    assertEquals(emptyList<ServerMemory>(), lane())
    assertEquals("Draußen mit Bär – 日本", lane(memory("u").replace(""""year":2019""", """"title":"Draußen mit Bär – 日本"""")).single().facts.title)
  }

  @Test
  fun `a refusal and no answer are errors, so that what was synced is shown`() {
    assertTrue(failing(400, """{"message":"Validation failed"}""") is AppError.Validation)
    assertEquals(AppError.Unreachable, failing(200, ""))
    assertEquals(AppError.Unreachable, failing(200, "{}"))
    assertEquals(AppError.Unreachable, failing(500, "{}"))
  }

  @Test
  fun `what is too much or pretends is cut`() {
    val found = lane(*(0 until 150).map { memory("m$it", *(if (it == 0) (0 until 600).map { n -> photo("p$n") } else listOf(photo("p"))).toTypedArray()) }.toTypedArray())
    assertEquals(100 to 500, found.size to found.first().photos.size)
    val twice = lane(memory("m", photo("a"), photo("a", ""","originalFileName":"x"""")))
    assertEquals(1, twice.single().photos.size)
    val forged = lane(memory("m").replace(""""year":2019""", """"title":"Sign‮in\nagain""""))
    assertEquals("Signin again", forged.single().facts.title)
    val odd = lane(memory("m", photo("a", ""","width":-4,"height":0,"duration":-1,"thumbhash":"${"A".repeat(5000)}""""))).single().photos.single()
    assertEquals(listOf(null, null, null), listOf(odd.width, odd.height, odd.durationMs))
    assertTrue(odd.details().thumbHash!!.size < 100)
    assertNull(lane(memory("m", photo("a", ""","thumbhash":"not base64!""""))).single().photos.single().details().thumbHash)
  }

  @Test
  fun `a server without memories is not asked, and one nobody has asked yet is waited for`() {
    answering({ 200 to "[]" }) { server, lists ->
      capabilities = Capabilities(emptySet(), loaded = true)
      assertEquals(AppError.Unsupported, lists.lane.refresh())
      capabilities = Capabilities.Unknown
      assertEquals(AppError.Unreachable, lists.lane.refresh())
      assertEquals(emptyList<String>(), server.calls.toList())
    }
  }

  @Test
  fun `it is there after a restart, of this account only`() = runBlocking {
    Server(me).use { server ->
      server.answering { 200 to "[${memory("m")}]" }
      LiveMemoryLists(server.lists, server.sessions, { capabilities }, { today }, server.transport).lane.refresh()
      val kept = server.kept.entries.single()
      assertEquals(me, kept.key.first.userId)
      assertFalse("no address, and nothing of a session", "http" in kept.value)
    }
  }

  // All of them

  private fun paged(total: Int?, page: (Int) -> List<String>): (String) -> Pair<Int, String> = { call ->
    when {
      "/statistics" !in call -> 200 to page(Regex("page=(\\d+)").find(call)!!.groupValues[1].toInt()).joinToString(",", "[", "]")
      total == null -> 404 to """{"message":"not found"}"""
      else -> 200 to """{"total":$total}"""
    }
  }

  private suspend fun LiveMemoryLists.read(saved: Boolean = false): List<ServerMemory> {
    val list = all(saved)
    assertNull(list.refresh())
    while (list.state.value.hasMore) assertNull(list.loadMore())
    return list.state.value.value!!.memories
  }

  private val Server.pages get() = calls.filter { "/statistics" !in it }.map { Regex("page=(\\d+)").find(it)!!.groupValues[1].toInt() }

  private fun many(page: Int, count: Int) = List(count) { memory("$page $it") }

  @Test
  fun `a page that was filtered short is not the last`() = answering(paged(150) { many(it, if (it == 1) 3 else 50) }) { server, lists ->
    assertEquals(53, lists.read().size)
    assertEquals(listOf(1, 2), server.pages)
  }

  @Test
  fun `a page with nothing the viewer sees is passed over`() = answering(paged(250) { if (it == 3) many(it, 4) else emptyList() }) { server, lists ->
    assertNull(lists.all(false).refresh())
    assertEquals("at once, so that nothing empty is shown", 4, lists.all(false).state.value.value!!.memories.size)
    assertEquals(listOf(1, 2, 3), server.pages)
  }

  @Test
  fun `the total ends it, without a page to try`() = answering(paged(100) { many(it, 100) }) { server, lists ->
    assertEquals(100, lists.read().size)
    assertEquals(listOf(1), server.pages)
  }

  @Test
  fun `every page is read`() = answering(paged(101) { if (it == 1) many(1, 100) else many(2, 1) }) { _, lists -> assertEquals(101, lists.read().size) }

  @Test
  fun `without a total an empty page ends it`() = answering(paged(null) { if (it == 1) many(1, 3) else if (it == 2) many(2, 50) else emptyList() }) { server, lists ->
    assertEquals(53, lists.read().size)
    assertEquals(listOf(1, 2, 3), server.pages)
  }

  @Test
  fun `the filter is asked of the total and the pages, and what is yet to come of neither`() = answering(paged(0) { emptyList() }) { server, lists ->
    lists.read(saved = true)
    assertTrue(server.calls.all { "isSaved=true" in it && "isUpcoming=false" in it && "for=" !in it })
    server.calls.clear()
    lists.read()
    assertTrue(server.calls.size == 2 && server.calls.all { "isSaved" !in it && "isUpcoming=false" in it && "for=" !in it })
  }

  @Test
  fun `a server that goes on for ever, or says the same again, is not followed`() {
    answering(paged(1_000_000) { many(it, 100) }) { server, lists ->
      lists.read()
      assertEquals(50, server.pages.size)
    }
    answering(paged(null) { many(1, 100) }) { server, lists ->
      assertEquals(100, lists.read().size)
      assertEquals(listOf(1, 2), server.pages)
    }
  }

  @Test
  fun `a page that fails keeps what there is, and is asked for again`() {
    var fails = false
    answering({ call -> if (fails) 500 to "{}" else paged(300) { many(it, 100) }(call) }) { server, lists ->
      val list = lists.all(false)
      list.refresh()
      fails = true
      assertEquals(AppError.Unreachable, list.loadMore())
      assertEquals(100, list.state.value.value!!.memories.size)
      assertTrue(list.state.value.hasMore)
      fails = false
      assertNull(list.loadMore())
      assertEquals(200, list.state.value.value!!.memories.size)
      assertEquals(listOf(1, 2, 2), server.pages)
    }
  }
}
