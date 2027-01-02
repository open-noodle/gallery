package de.opennoodle.gallery.core.rest

import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiCallerTest {
  @Serializable
  private data class Pong(val res: String, val since: String? = null)

  private fun answering(body: String): Pong = MockWebServer().use { server ->
    server.start()
    server.enqueue(MockResponse.Builder().body(body).build())
    runBlocking { ApiCaller(HttpTransport(OkHttpClient().patient(), { server.url("/api") })).fetch("GET", listOf("server", "ping")) }
  }

  @Test
  fun `fields of a newer server are ignored at any depth, and those of an older one are absent`() {
    assertEquals(Pong("pong"), answering("""{"res":"pong","new":1,"extra":{"deep":[{"x":1}]}}"""))
  }

  @Test
  fun `an answer that cannot be decoded is our bug, and its text goes nowhere`() {
    for (answer in listOf("""{"res":{"password":"hunter2"}}""", """{"password":"hunter2"}""")) {
      val e = assertThrows(AppException::class.java) { answering(answer) }
      assertTrue(e.error is AppError.Bug)
      assertFalse(generateSequence<Throwable>(e) { it.cause }.any { "hunter2" in it.message.orEmpty() })
    }
  }
}
