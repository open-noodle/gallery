package de.opennoodle.gallery.core.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class DeepLinkParserTest {
  private val id = RemoteId.parse("0a1b2c3d-4e5f-6071-8293-a4b5c6d7e8f9")!!
  private val other = RemoteId.parse("ffffffff-4e5f-6071-8293-a4b5c6d7e8f9")!!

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
    "people?id=$id&space=$other" to Route.Person(id, other),
    "people?id=$id&space=abc" to null,
    "people?space=$other" to null,
    "asset?id=$id&in=space:$other" to Route.Asset(id, space = other),
    "asset?id=$id&in=album:$other" to Route.Asset(id, album = other),
    "asset?id=$id&in=space:abc" to Route.Asset(id),
    "asset?id=$id&in=person:$other" to Route.Asset(id),
    "asset?id=$id&in=all" to Route.Asset(id),
    "asset?in=space:$other" to null,
    "backup" to Route.Backup,
    "cleanup" to Route.Cleanup,
    "cleanup?queue=space_hogs" to Route.CleanupQueue("space_hogs"),
    "cleanup?queue=" to Route.Cleanup,
    "cleanup?queue=blurry" to Route.CleanupQueue("blurry"),
    "cleanup?queue=large_videos" to Route.Cleanup,
    "search" to Route.Search(DeepLinkParser.LIBRARY_SEARCH),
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
  fun `spaces is the Spaces tab, signed in or not yet`() {
    for (scheme in listOf("immich", "noodle-gallery")) for (signedIn in listOf(true, false)) {
      assertEquals(DeepLink.Select(Tab.Spaces), DeepLinkParser.parse("$scheme://spaces", signedIn))
      assertEquals(DeepLink.Select(Tab.Spaces), DeepLinkParser.parse("$scheme://SPACES?x=1", signedIn))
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

  /** `deep_link.service.dart`'s `handleMyImmichApp`, on the host branding registers and the one its code tests. */
  private val web: Map<String, DeepLink> = mapOf(
    "/" to DeepLink.Home,
    "" to DeepLink.Home,
    "/photos/$id" to DeepLink.Open(Route.Asset(id)),
    "/photos/$id/" to DeepLink.Open(Route.Asset(id)),
    "/photos/${id.toString().uppercase()}" to DeepLink.Open(Route.Asset(id)),
    "/albums/$id" to DeepLink.Open(Route.Album(id)),
    "/albums/$id/photos/$other" to DeepLink.Open(Route.Asset(other, id)),
    "/people/$id" to DeepLink.Open(Route.Person(id)),
    "/memory" to DeepLink.Open(Route.Memory()),
    "/spaces/$id" to DeepLink.Open(Route.Space(id)),
    "/shared-links" to DeepLink.Open(Route.SharedLinks),
    "/shared-links/$id" to DeepLink.Open(Route.SharedLink(id)),
    "/user-settings" to DeepLink.Open(Route.Settings),
    // The links of the server's mails (web/src/routes/link).
    "/link?target=home" to DeepLink.Home,
    "/link?target=view_asset&id=$id" to DeepLink.Open(Route.Asset(id)),
    "/link?target=unsubscribe" to DeepLink.Open(Route.NotificationSettings),
    "/link?target=view_asset" to DeepLink.Unsupported,
    "/link?target=activate_license&licenseKey=IMCL-1" to DeepLink.Unsupported,
    "/link?target=backups" to DeepLink.Unsupported,
    "/link" to DeepLink.Unsupported,
    // Flutter finds its patterns anywhere in the path; here a path is what it says and nothing else.
    "/evil/photos/$id" to DeepLink.Unsupported,
    "/photos/$id/evil" to DeepLink.Unsupported,
    "/photos/$id/$other" to DeepLink.Unsupported,
    "/albums/$id/people/$other" to DeepLink.Unsupported,
    "/photos/abc" to DeepLink.Unsupported,
    "/photos" to DeepLink.Unsupported,
    "/memory/$id" to DeepLink.Unsupported,
    "/locked" to DeepLink.Unsupported,
    "/auth/login" to DeepLink.Unsupported,
    "/admin" to DeepLink.Unsupported,
    "/photos/..%2Fadmin" to DeepLink.Unsupported,
  )

  @Test
  fun `a web link opens on the signed-in server what its path names, on either host`() {
    for (host in listOf("my.immich.app", "my.noodle.gallery", "MY.Immich.App")) for ((path, expected) in web) {
      val link = "https://$host$path"
      assertEquals(link, expected, DeepLinkParser.parse(link, signedIn = true))
      val waiting = (expected as? DeepLink.Open)?.let { DeepLink.NeedsSession(it.route) } ?: expected
      assertEquals(link, waiting, DeepLinkParser.parse(link, signedIn = false))
    }
  }

  @Test
  fun `a web link of any other server, or that names one, is nothing`() {
    for (link in listOf(
      "http://my.immich.app/photos/$id",
      "https://my.immich.app.evil.com/photos/$id",
      "https://evil.com/photos/$id",
      "https://evil.com/my.immich.app/photos/$id",
      "https://my.immich.app:8443/photos/$id",
      "https://user@my.immich.app/photos/$id",
      "https://my.immich.app./photos/$id",
      "https://immich.app/photos/$id",
      "https://xn--my-immich-app/photos/$id",
      "ftp://my.immich.app/photos/$id",
      "https:///photos/$id",
      "https://my.immich.app\\@evil.com/photos/$id",
    )) assertEquals(link, DeepLink.Unsupported, DeepLinkParser.parse(link, signedIn = true))
  }

  @Test
  fun `what a link carries besides its place is never used`() {
    // No address, account or token is taken from a link: it opens a place on the server the user is signed in to, or nothing.
    for (link in listOf(
      "https://my.immich.app/photos/$id?server=https://evil.com&token=x",
      "https://my.immich.app/photos/$id#https://evil.com",
      "immich://asset?id=$id&server=https://evil.com&url=https://evil.com",
      "https://my.immich.app/link?target=view_asset&id=$id&server=https://evil.com",
    )) assertEquals(link, DeepLink.Open(Route.Asset(id)), DeepLinkParser.parse(link, signedIn = true))
  }

  @Test
  fun `no link signs out, signs in, leads to the sign-in, or to what another app handed over`() {
    for (link in listOf(
      "immich://incoming?batch=0123456789abcdef", "immich://openedfile?batch=0123456789abcdef", "https://my.immich.app/incoming/0123456789abcdef","immich://connect", "immich://logout", "immich://login?server=https://evil.com", "https://my.immich.app/auth/login", "app.immich:///oauth-callback?code=1")) {
      assertEquals(link, DeepLink.Unsupported, DeepLinkParser.parse(link, signedIn = false))
    }
  }

  @Test
  fun `a route survives being saved`() {
    for (route in routes.values.filterNotNull() + Route.Connect + Route.Asset(id, id) + Route.Incoming("0123456789abcdef") + Route.OpenedFile("0123456789abcdef")) {
      assertEquals(route, Json.decodeFromString<Route>(Json.encodeToString<Route>(route)))
    }
  }
}
