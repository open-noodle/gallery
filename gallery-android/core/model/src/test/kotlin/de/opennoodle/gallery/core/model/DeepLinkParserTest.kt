package de.opennoodle.gallery.core.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class DeepLinkParserTest {
  private val id = RemoteId.parse("0a1b2c3d-4e5f-6071-8293-a4b5c6d7e8f9")!!

  private val routes: Map<String, Route?> = mapOf(
    "memory" to Route.Memory(),
    "memory?id=$id" to Route.Memory(id),
    "memory?id=" to null,
    "memory?id=abc" to null,
    "asset?id=$id" to Route.Asset(id),
    "asset?id=${id.toString().uppercase()}" to Route.Asset(id),
    "asset/?id=$id" to Route.Asset(id),
    "ASSET?id=$id" to Route.Asset(id),
    "asset?x=1&id=$id" to Route.Asset(id),
    "asset" to null,
    "asset?id=" to null,
    "asset?id=abc" to null,
    "asset?id=abc&id=$id" to Route.Asset(id),
    "asset/$id" to null,
    "album?id=$id" to Route.Album(id),
    "album" to null,
    "space?id=$id" to Route.Space(id),
    "space?id=1" to null,
    "people?id=$id" to Route.Person(id),
    "people" to null,
    "activity?albumId=$id" to Route.AlbumActivity(id),
    "activity?id=$id" to null,
    "" to null,
    "settings" to null,
    "oauth-callback?code=1" to null,
  )

  @Test
  fun `every link opens the same thing in both schemes, or asks for a session first`() {
    for (scheme in listOf("immich", "noodle-gallery", "IMMICH")) {
      for ((link, route) in routes) {
        val uri = "$scheme://$link"
        val open = route?.let { DeepLink.Open(it) } ?: DeepLink.Unsupported
        val needsSession = route?.let { DeepLink.NeedsSession(it) } ?: DeepLink.Unsupported
        assertEquals(uri, open, DeepLinkParser.parse(uri, signedIn = true))
        assertEquals(uri, needsSession, DeepLinkParser.parse(uri, signedIn = false))
      }
    }
  }

  @Test
  fun `other schemes and broken links are unsupported`() {
    for (link in listOf(
      "https://asset?id=$id",
      "app.immich:///oauth-callback",
      "content://asset?id=$id",
      "immich:asset?id=$id",
      "immich:///asset?id=$id",
      "immich://asset?id=$id|",
      "immich://%zz",
      "not a link",
      "",
    )) assertEquals(link, DeepLink.Unsupported, DeepLinkParser.parse(link, signedIn = true))
  }

  @Test
  fun `no link leads into the locked folder`() {
    for (scheme in listOf("immich", "noodle-gallery")) for (place in listOf("locked", "locked-folder", "lockedFolder", "LockedFolder", "pin", "photos?visibility=locked", "")) {
      val link = "$scheme://$place"
      assertEquals(link, DeepLink.Unsupported, DeepLinkParser.parse(link, signedIn = true))
    }
  }

  @Test
  fun `a route survives being saved`() {
    for (route in routes.values.filterNotNull() + Route.Connect + Route.Asset(id, id)) {
      assertEquals(route, Json.decodeFromString<Route>(Json.encodeToString<Route>(route)))
    }
  }
}
