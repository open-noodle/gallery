package de.opennoodle.gallery.core.http

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A Gallery server takes this app for Gallery by `x-gallery-app` alone, which [galleryHttpClient] puts on every request. So nothing that
 * ships may reach the server another way: uploads, pictures, videos, the socket, the widgets and the share sheet all use that client.
 */
class OneClientRuleTest {
  private val root = File(System.getProperty("user.dir")).resolve("../..").canonicalFile

  @Test
  fun `the only others are the map's, which never asks the server, and Media3's for a file on the phone`() {
    val shipped = root.walkTopDown().onEnter { it.name != "build" && !it.name.startsWith(".") }
      .filter { it.extension == "kt" && "/src/main/" in it.invariantSeparatorsPath }.filterNot { it.relativeTo(root).path.substringBefore('/') in setOf("bench", "testing") }.toList()
    assertTrue("${shipped.size} files", shipped.size > 500)
    val found = shipped.flatMap { file -> CLIENT.findAll(file.readText()).map { "${file.name}: ${it.value}" } }
    assertEquals(listOf("HttpTransport.kt: OkHttpClient.Builder(", "TileClient.kt: OkHttpClient.Builder(", "Viewer.kt: DefaultDataSource.Factory("), found.sorted())
  }

  private companion object {
    val CLIENT = Regex("""\bOkHttpClient(\.Builder)?\(|\bDefaultHttpDataSource\b|\bDefaultDataSource\.Factory\(|\bDownloadManager\b|\bWebView\(|\.openConnection\(|\.openStream\(|java\.net\.http|io\.ktor""")
  }
}
