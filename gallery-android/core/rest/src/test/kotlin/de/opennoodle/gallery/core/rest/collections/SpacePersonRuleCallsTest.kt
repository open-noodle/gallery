package de.opennoodle.gallery.core.rest.collections

import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.ApiCaller
import de.opennoodle.gallery.core.rest.connect.ServerFacts
import de.opennoodle.gallery.core.rest.connect.ServerFeatures
import de.opennoodle.gallery.core.rest.connect.ServerVersion
import de.opennoodle.gallery.core.rest.patient
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpacePersonRuleCallsTest {
  private val spaceId = "11111111-1111-4111-8111-111111111111"
  private val personId = "22222222-2222-4222-8222-222222222222"
  private val first = "33333333-3333-4333-8333-333333333333"
  private val second = "44444444-4444-4444-8444-444444444444"
  private val profile = """{"personGroupId":"$personId","name":"Ann"}"""
  private val space = RemoteId.parse(spaceId)!!
  private val person = RemoteId.parse(personId)!!
  private val path = "/api/shared-spaces/$spaceId/person-auto-add"
  private val server = MockWebServer().apply { start() }
  private val calls = SpacePersonRuleCalls(ApiCaller(HttpTransport(OkHttpClient().patient(), { server.url("/api") })))

  @After fun close() = server.close()

  private fun answer(body: String) =
    server.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build())

  private fun off(supported: Boolean? = true): String {
    val extra = supported?.let { ""","supportsIncludeExisting":$it""" }.orEmpty()
    return """{"state":"off","mode":"review","profile":null,"revision":null,"enabledAt":null,"pendingCount":0$extra}"""
  }

  private fun rule(revision: String, state: String = "active", mode: String = "automatic", remaining: Int = 0): String =
    """{"state":"$state","mode":"$mode","revision":"$revision","profile":$profile,"pendingCount":0,
       "enabledAt":"2026-01-02T03:04:05.000Z","supportsIncludeExisting":true,"existingRemaining":$remaining}"""

  private fun request(method: String, target: String = path, body: String? = null): HttpUrl {
    val sent = server.takeRequest()
    assertEquals(method, sent.method)
    assertEquals(target, sent.url.encodedPath)
    if (body != null) {
      assertEquals(Json.parseToJsonElement(body), Json.parseToJsonElement(requireNotNull(sent.body).utf8()))
    }
    return sent.url
  }

  @Test
  fun `only an explicit server feature enables auto-add`() {
    for (value in listOf(true, false, null)) {
      val json = value?.let { """{"spacePersonAutoAdd":$it}""" } ?: "{}"
      val features = ApiCaller.json.decodeFromString<ServerFeatures>(json)
      val facts = ServerFacts(ServerVersion(6, 0, 0), features)
      assertEquals(value == true, Capability.SpacePersonAutoAdd in facts.capabilities())
    }
  }

  @Test
  fun `a new rule shares only new photos and sends an explicit null revision`() = runBlocking {
    answer(off())
    answer(rule(first))
    val off = calls.get(space)
    assertNull(off.revision)
    assertNull(off.profile)
    assertEquals(true, off.supportsIncludeExisting)
    val saved = calls.save(space, off, person)
    assertEquals(RemoteId.parse(first), saved.revision)
    assertEquals(person, saved.profile?.personGroupId)
    request("GET")
    request("PUT", body = """{"state":"active","mode":"automatic","personGroupId":"$personId","expectedRevision":null,"includeExisting":false}""")
    assertEquals(2, server.requestCount)
  }

  @Test
  fun `sharing existing photos requires opt-in and uses the current revision`() = runBlocking {
    answer(rule(first))
    answer(rule(second, remaining = 3))
    val saved = calls.save(space, calls.get(space), person, includeExisting = true)
    assertEquals(RemoteId.parse(second), saved.revision)
    assertEquals(3L, saved.existingRemaining)
    request("GET")
    request("PUT", body = """{"state":"active","mode":"automatic","personGroupId":"$personId","expectedRevision":"$first","includeExisting":true}""")
    assertEquals(2, server.requestCount)
  }

  @Test
  fun `an unsupported server never receives the option`() = runBlocking {
    for (supported in listOf(null, false)) {
      answer(off(supported))
      answer(rule(first))
      val off = calls.get(space)
      assertEquals(false, off.supportsIncludeExisting)
      assertEquals(0L, off.existingRemaining)
      calls.save(space, off, person, includeExisting = true)
      request("GET")
      request("PUT", body = """{"state":"active","mode":"automatic","personGroupId":"$personId","expectedRevision":null}""")
    }
    assertEquals(4, server.requestCount)
  }

  @Test
  fun `pause resume and delete use successive revisions without changing mode or importing photos`() = runBlocking {
    val original = "55555555-5555-4555-8555-555555555555"
    for (mode in listOf("review", "automatic")) {
      answer(rule(first, state = "paused", mode = mode))
      answer(rule(second, mode = mode))
      answer(off())
      val paused = calls.pause(space, RemoteId.parse(original)!!)
      val resumed = calls.resume(space, paused)
      val deleted = calls.delete(space, requireNotNull(resumed.revision))
      assertNull(deleted.revision)
      assertNull(deleted.profile)
      request("POST", "$path/pause", """{"expectedRevision":"$original"}""")
      request("PUT", body = """{"state":"active","mode":"$mode","personGroupId":"$personId","expectedRevision":"$first","includeExisting":false}""")
      request("DELETE", body = """{"expectedRevision":"$second"}""")
    }
    assertEquals(6, server.requestCount)
  }

  @Test
  fun `searches the space's eligible people and forwards the opaque cursor`() = runBlocking {
    answer("""{"items":[$profile],"nextCursor":"A+/="}""")
    answer("""{"items":[],"nextCursor":null}""")
    val page = calls.people(space, "Ann & Zoë", null)
    assertEquals(person, page.items.single().personGroupId)
    assertEquals("A+/=", page.nextCursor)
    val last = calls.people(space, "Ann & Zoë", page.nextCursor)
    assertTrue(last.items.isEmpty())
    assertNull(last.nextCursor)
    val urls = List(2) { request("GET", "$path/people") }
    assertEquals(List(2) { listOf("Ann & Zoë") }, urls.map { it.queryParameterValues("search") })
    assertEquals(listOf(emptyList<String>(), listOf("A+/=")), urls.map { it.queryParameterValues("cursor") })
    assertEquals(2, server.requestCount)
  }
}
