package de.opennoodle.gallery.testing

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.Description
import org.junit.runners.model.Statement

/** The matching rule of the contract READMEs, written as scenarios. The Dart loopback servers are the model for each. */
class ContractServerTest {
  @get:Rule val folder = TemporaryFolder()
  private val client = OkHttpClient()

  private fun fixture(
    file: String,
    method: String = "GET",
    path: String = "/api/things",
    query: String? = null,
    body: String? = null,
    status: Int = 200,
    response: String? = """{"ok":true}""",
  ) {
    val request = buildString {
      append("""{"method":"$method","path":"$path"""")
      if (query != null) append(""","query":$query""")
      if (body != null) append(""","body":$body""")
      append("}")
    }
    val responseJson = """{"status":$status${if (response != null) ""","body":$response""" else ""}}"""
    folder.root.resolve("$file.json").writeText("""{"description":"x","request":$request,"response":$responseJson}""")
  }

  private class Reply(val code: Int, val body: String)

  private fun serve(once: Boolean = false, include: (String) -> Boolean = { true }, block: (ContractServer) -> Unit): ContractDispatcher {
    val server = ContractServer(ContractFixtures.load(folder.root, include), once)
    server.start()
    try {
      block(server)
    } finally {
      server.stop() // scenarios that expect an unmatched request check `unmatched` themselves
    }
    return server.dispatcher
  }

  private fun send(server: ContractServer, method: String = "GET", target: String = "/things", body: String? = null): Reply {
    val request = Request.Builder().url(server.endpoint + target)
      .method(method, body?.toRequestBody("application/json".toMediaType()) ?: if (method == "GET" || method == "DELETE") null else "".toRequestBody())
      .header("x-anything", "ignored")
      .build()
    client.newCall(request).execute().use { return Reply(it.code, it.body.string()) }
  }

  private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

  @Test
  fun `a request equal in method, path, query and body gets the recorded status and body`() {
    fixture("a", method = "POST", path = "/api/things", query = """{"k":"v"}""", body = """{"x":1}""", status = 201, response = """{"id":7}""")
    serve { s ->
      val r = send(s, "POST", "/things?k=v", """{"x":1}""")
      assertEquals(201, r.code)
      assertEquals(json("""{"id":7}"""), json(r.body))
    }
  }

  @Test
  fun `a different method or path is unmatched with 599, and headers are never matched`() {
    fixture("a", method = "GET", path = "/api/things")
    val d = serve { s ->
      assertEquals(599, send(s, "DELETE", "/things").code)
      assertEquals(599, send(s, "GET", "/other").code)
      assertEquals(599, send(s, "GET", "/things/1").code)
      assertEquals(200, send(s, "GET", "/things").code)
    }
    assertEquals(3, d.unmatched.size)
    assertEquals(listOf("a"), d.served)
  }

  @Test
  fun `query keys are unordered but a key on one side only is a mismatch`() {
    fixture("a", query = """{"a":"1","b":"2"}""")
    serve { s ->
      assertEquals(200, send(s, target = "/things?b=2&a=1").code)
      assertEquals(599, send(s, target = "/things?a=1").code)
      assertEquals(599, send(s, target = "/things?a=1&b=2&c=3").code)
      assertEquals(599, send(s, target = "/things").code)
    }
  }

  @Test
  fun `a fixture without a query matches only a request without one`() {
    fixture("a")
    serve { s ->
      assertEquals(200, send(s, target = "/things").code)
      assertEquals(200, send(s, target = "/things?").code)
      assertEquals(599, send(s, target = "/things?a=1").code)
    }
  }

  @Test
  fun `a repeated query key is a list whose order counts, and a scalar is a one-element list`() {
    fixture("a", query = """{"id":["1","2"],"n":3,"flag":true}""")
    serve { s ->
      assertEquals(200, send(s, target = "/things?id=1&id=2&n=3&flag=true").code)
      assertEquals(200, send(s, target = "/things?id=1&flag=true&n=3&id=2").code)
      assertEquals(599, send(s, target = "/things?id=2&id=1&n=3&flag=true").code)
      assertEquals(599, send(s, target = "/things?id=1&n=3&flag=true").code)
      assertEquals(599, send(s, target = "/things?id=1&id=2&n=3&n=3&flag=true").code)
    }
  }

  @Test
  fun `query values are percent-decoded, a plus is a space, and a key with no equals sign has an empty value`() {
    fixture("a", query = """{"q":"a b","tag":"","city":"Zürich"}""")
    serve { s ->
      assertEquals(200, send(s, target = "/things?q=a+b&tag&city=Z%C3%BCrich").code)
      assertEquals(200, send(s, target = "/things?q=a%20b&tag=&city=Z%C3%BCrich").code)
    }
  }

  @Test
  fun `a body is compared as JSON, ignoring object key order but not array order`() {
    fixture("a", method = "POST", body = """{"a":[1,2],"b":{"c":"d","e":null}}""")
    serve { s ->
      assertEquals(200, send(s, "POST", "/things", """{"b":{"e":null,"c":"d"},"a":[1,2]}""").code)
      assertEquals(599, send(s, "POST", "/things", """{"a":[2,1],"b":{"c":"d","e":null}}""").code)
      assertEquals(599, send(s, "POST", "/things", """{"a":[1,2],"b":{"c":"d"}}""").code)
      assertEquals(599, send(s, "POST", "/things", """{"a":[1,2],"b":{"c":"d","e":null},"z":1}""").code)
    }
  }

  @Test
  fun `a null value and an absent key are different`() {
    fixture("a", method = "POST", body = """{"tagIds":null}""")
    serve { s ->
      assertEquals(200, send(s, "POST", "/things", """{"tagIds":null}""").code)
      assertEquals(599, send(s, "POST", "/things", "{}").code)
      assertEquals(599, send(s, "POST", "/things", """{"tagIds":[]}""").code)
    }
  }

  @Test
  fun `a number matches by value, so 1 and 1_0 are one number`() {
    fixture("a", method = "POST", body = """{"size":1,"ratio":0.5}""")
    serve { s ->
      assertEquals(200, send(s, "POST", "/things", """{"size":1.0,"ratio":0.50}""").code)
      assertEquals(599, send(s, "POST", "/things", """{"size":2,"ratio":0.5}""").code)
      assertEquals(599, send(s, "POST", "/things", """{"size":"1","ratio":0.5}""").code)
    }
  }

  @Test
  fun `no body in the fixture means no body in the request, and a body in the fixture needs one`() {
    fixture("none", method = "POST", path = "/api/none")
    fixture("null", method = "POST", path = "/api/null", body = "null")
    serve { s ->
      assertEquals(200, send(s, "POST", "/none").code)
      assertEquals(599, send(s, "POST", "/none", "null").code)
      assertEquals(599, send(s, "POST", "/none", "{}").code)
      assertEquals(200, send(s, "POST", "/null", "null").code)
      assertEquals(599, send(s, "POST", "/null").code)
    }
  }

  @Test
  fun `a body that is not JSON is unmatched, never an error that hangs the client`() {
    fixture("a", method = "POST", body = "{}")
    val d = serve { s -> assertEquals(599, send(s, "POST", "/things", "{not json").code) }
    assertEquals(1, d.unmatched.size)
  }

  @Test
  fun `search serves the first matching file every time, in file-name order`() {
    fixture("010-first", response = """{"n":1}""")
    fixture("020-second", response = """{"n":2}""")
    val d = serve(once = false) { s ->
      repeat(3) { assertEquals(json("""{"n":1}"""), json(send(s).body)) }
    }
    assertEquals(listOf("010-first", "010-first", "010-first"), d.served)
    assertEquals(emptyList<String>(), d.unmatched)
  }

  @Test
  fun `cleanup serves each file once in file order, and a request with none left is unmatched`() {
    fixture("010-first", response = """{"n":1}""")
    fixture("020-second", response = """{"n":2}""")
    val d = serve(once = true) { s ->
      assertEquals(json("""{"n":1}"""), json(send(s).body))
      assertEquals(json("""{"n":2}"""), json(send(s).body))
      assertEquals(599, send(s).code)
    }
    assertEquals(listOf("010-first", "020-second"), d.served)
    assertEquals(1, d.unmatched.size)
  }

  @Test
  fun `a script fixture is used up only by a request that matches it`() {
    fixture("010-a", path = "/api/a", response = """{"n":"a"}""")
    fixture("020-b", path = "/api/b", response = """{"n":"b"}""")
    fixture("030-a-again", path = "/api/a", response = """{"n":"a2"}""")
    serve(once = true) { s ->
      assertEquals(json("""{"n":"b"}"""), json(send(s, target = "/b").body))
      assertEquals(json("""{"n":"a"}"""), json(send(s, target = "/a").body))
      assertEquals(json("""{"n":"a2"}"""), json(send(s, target = "/a").body))
    }
  }

  @Test
  fun `a 204 has no body, an error status keeps its recorded body, and a body is JSON`() {
    fixture("010-gone", method = "DELETE", status = 204, response = null)
    fixture("020-missing", path = "/api/missing", status = 404, response = """{"message":"Cannot GET"}""")
    serve { s ->
      val gone = send(s, "DELETE")
      assertEquals(204, gone.code)
      assertEquals("", gone.body)
      val missing = send(s, target = "/missing")
      assertEquals(404, missing.code)
      assertEquals(json("""{"message":"Cannot GET"}"""), json(missing.body))
    }
  }

  @Test
  fun `include leaves out the fixtures a test does not serve`() {
    fixture("010-a", path = "/api/a")
    fixture("020-b", path = "/api/b")
    val d = serve(include = { it == "020-b" }) { s ->
      assertEquals(599, send(s, target = "/a").code)
      assertEquals(200, send(s, target = "/b").code)
    }
    assertEquals(listOf("GET /api/a", "GET /api/b"), d.requests)
  }

  @Test
  fun `the rule fails the test when a request went unmatched, and passes when none did`() {
    fixture("a")
    fun run(path: String) {
      val rule = ContractServer(ContractFixtures.load(folder.root), once = false)
      rule.apply(object : Statement() {
        override fun evaluate() {
          send(rule, target = path)
        }
      }, Description.EMPTY).evaluate()
    }
    run("/things")
    val e = assertThrows(AssertionError::class.java) { run("/nope") }
    assertTrue(e.message, "GET /api/nope" in e.message!!)
  }

  @Test
  fun `a fixture file with no body key and one with a null body load as different things`() {
    fixture("none")
    fixture("null", body = "null")
    val (none, withNull) = ContractFixtures.load(folder.root)
    assertNull(none.body)
    assertEquals(kotlinx.serialization.json.JsonNull, withNull.body)
  }

  @Test
  fun `every recorded search request is answered with its recorded response`() {
    val fixtures = ContractFixtures.load(java.io.File(System.getProperty("gallery.contracts.dir"), "search_contract"))
    assertTrue(fixtures.size > 500)
    val rule = ContractServer(fixtures, once = false)
    rule.start()
    try {
      for (f in fixtures) {
        val first = fixtures.first { it.method == f.method && it.path == f.path && it.query == f.query && it.body == f.body }
        val query = f.query?.entries?.flatMap { (k, vs) -> vs.map { k to it } }?.joinToString("&", "?") { (k, v) -> "$k=" + java.net.URLEncoder.encode(v, "UTF-8") }.orEmpty()
        val request = Request.Builder().url(rule.endpoint.removeSuffix("/api") + f.path + query)
          .method(f.method, f.body?.let { it.toString().toRequestBody() } ?: if (f.method == "GET") null else "".toRequestBody())
          .build()
        client.newCall(request).execute().use { r ->
          assertEquals(f.name, first.status, r.code)
          if (first.responseBody != null && first.status != 204) assertEquals(f.name, first.responseBody, json(r.body.string()))
        }
      }
      assertEquals(emptyList<String>(), rule.dispatcher.unmatched)
    } finally {
      rule.stop()
    }
  }

  @Test
  fun `the cleanup script is served in file order, each file once, and one more request fails`() {
    val fixtures = ContractFixtures.load(java.io.File(System.getProperty("gallery.contracts.dir"), "cleanup_contract"))
    assertTrue(fixtures.size > 70)
    val server = ContractServer(fixtures, once = true)
    server.start()
    try {
      for (f in fixtures) {
        val query = f.query?.entries?.flatMap { (k, vs) -> vs.map { k to it } }?.joinToString("&", "?") { (k, v) -> "$k=" + java.net.URLEncoder.encode(v, "UTF-8") }.orEmpty()
        val request = Request.Builder().url(server.endpoint.removeSuffix("/api") + f.path + query)
          .method(f.method, f.body?.let { it.toString().toRequestBody() } ?: if (f.method == "GET") null else "".toRequestBody())
          .build()
        client.newCall(request).execute().use { r ->
          assertEquals(f.name, f.status, r.code)
          if (f.status != 204 && f.responseBody != null) assertEquals(f.name, f.responseBody, json(r.body.string()))
        }
      }
      assertEquals(fixtures.map { it.name }, server.dispatcher.served)
      assertEquals(emptyList<String>(), server.dispatcher.unmatched)
      val again = fixtures.first()
      val query = again.query?.entries?.flatMap { (k, vs) -> vs.map { k to it } }?.joinToString("&", "?") { (k, v) -> "$k=" + java.net.URLEncoder.encode(v, "UTF-8") }.orEmpty()
      client.newCall(Request.Builder().url(server.endpoint.removeSuffix("/api") + again.path + query).build()).execute().use {
        assertEquals(599, it.code)
      }
      assertEquals(1, server.dispatcher.unmatched.size)
    } finally {
      server.stop()
    }
  }
}
