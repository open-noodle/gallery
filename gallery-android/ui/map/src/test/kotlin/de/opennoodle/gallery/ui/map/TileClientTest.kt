package de.opennoodle.gallery.ui.map

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Request
import okio.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class TileClientTest {
  private val server = MockWebServer().apply { start() }

  @After fun end() = server.close()

  private fun get(most: Long) = tileClient("Gallery/1", most).newCall(Request.Builder().url(server.url("/style.json")).header("User-Agent", "Other").build()).execute().use { it.body.string() }

  @Test
  fun `a tile says nothing of the session`() {
    server.enqueue(MockResponse.Builder().body("tile").addHeader("Set-Cookie", "a=b").build())
    server.enqueue(MockResponse.Builder().body("tile").build())
    assertEquals("tile", get(10))
    get(10)
    for (asked in listOf(server.takeRequest(), server.takeRequest())) {
      assertEquals("Gallery/1", asked.headers["User-Agent"])
      assertNull(asked.headers["Cookie"])
      assertNull(asked.headers["Authorization"])
      assertNull(asked.headers["x-gallery-app"])
    }
  }

  @Test
  fun `an answer without end is not read to its end`() {
    server.enqueue(MockResponse.Builder().body("x".repeat(11)).build())
    assertThrows(IOException::class.java) { get(10) }
    server.enqueue(MockResponse.Builder().chunkedBody("x".repeat(11), 2).build())
    assertThrows(IOException::class.java) { get(10) }
    server.enqueue(MockResponse.Builder().chunkedBody("x".repeat(10), 2).build())
    assertEquals(10, get(10).length)
  }
}
