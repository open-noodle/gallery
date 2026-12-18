package de.opennoodle.gallery.core.model

import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder

sealed interface DeepLink {
  data class Open(val route: Route) : DeepLink

  /** Sign in first, then go to [route]. */
  data class NeedsSession(val route: Route) : DeepLink

  data object Unsupported : DeepLink

  /** The app as it is: a link to the start page. */
  data object Home : DeepLink

  /** A place of the bar, at its start. */
  data class Select(val tab: Tab) : DeepLink
}

/**
 * Same links as the Flutter app's `DeepLinkService`: in its schemes the destination is the URI's host, its id a query parameter
 * (`handleScheme`); on the web hosts it is the path of the web app (`handleMyImmichApp`), which such a host forwards to whatever
 * server its visitor uses. So a link names a place and never a server: it opens on the server the user is signed in to, and
 * nothing else it carries is read. Whether the id exists is for the destination to find out.
 */
object DeepLinkParser {
  private val schemes = setOf("immich", "noodle-gallery")

  /** Branding registers the second in the Flutter app's manifest, while its code tests the first. */
  val webHosts = setOf("my.immich.app", "my.noodle.gallery")

  /** `searchRoute(SearchScope.Photos())`, which this module cannot see; a test of the app holds them the same. */
  const val LIBRARY_SEARCH = """{"type":"de.opennoodle.gallery.core.rest.search.SearchScope.Photos"}"""

  /** The quick wins' names, `CleanupQueue.quickWins`, which this module cannot see; a test of the app holds them the same. */
  val CLEANUP_QUEUES = setOf("space_hogs", "bursts", "screenshots", "duplicates", "blurry")

  fun parse(link: String, signedIn: Boolean): DeepLink {
    val uri = try {
      URI(link)
    } catch (_: URISyntaxException) {
      return DeepLink.Unsupported
    }
    val found = if (uri.scheme?.lowercase() == "https") web(uri) else scheme(uri)
    return when (found) {
      null -> DeepLink.Unsupported
      Found.Home -> DeepLink.Home
      is Found.Tab -> DeepLink.Select(found.tab)
      is Found.To -> if (signedIn) DeepLink.Open(found.route) else DeepLink.NeedsSession(found.route)
    }
  }

  private sealed interface Found {
    data object Home : Found

    data class Tab(val tab: de.opennoodle.gallery.core.model.Tab) : Found

    data class To(val route: Route) : Found
  }

  /** The widgets' links name a tab too. */
  private fun scheme(uri: URI): Found? =
    if (uri.scheme?.lowercase() in schemes && uri.authority?.lowercase() == "spaces") Found.Tab(Tab.Spaces) else route(uri)?.let { Found.To(it) }

  /** Only the whole path, segment by segment; the host exactly, without a port or a user. */
  private fun web(uri: URI): Found? {
    if (uri.rawAuthority?.lowercase() !in webHosts) return null
    val parts = uri.rawPath.orEmpty().split('/').filter { it.isNotEmpty() }
    val ids = parts.map(RemoteId::parse)
    val route = when {
      parts.isEmpty() -> return Found.Home
      parts.size == 2 && parts[0] == "photos" -> ids[1]?.let { Route.Asset(it) }
      parts.size == 2 && parts[0] == "albums" -> ids[1]?.let { Route.Album(it) }
      parts.size == 4 && parts[0] == "albums" && parts[2] == "photos" -> ids[3]?.let { asset -> ids[1]?.let { Route.Asset(asset, it) } }
      parts.size == 2 && parts[0] == "people" -> ids[1]?.let { Route.Person(it) }
      parts.size == 2 && parts[0] == "spaces" -> ids[1]?.let { Route.Space(it) }
      parts == listOf("memory") -> Route.Memory()
      parts == listOf("shared-links") -> Route.SharedLinks
      parts.size == 2 && parts[0] == "shared-links" -> ids[1]?.let { Route.SharedLink(it) }
      parts == listOf("user-settings") -> Route.Settings
      parts == listOf("link") -> return mail(query(uri.rawQuery))
      else -> null
    }
    return route?.let { Found.To(it) }
  }

  /** What `web/src/routes/link` makes of the links in the server's mails, where it is a page of this app. */
  private fun mail(query: Map<String, String>): Found? = when (query["target"]) {
    "home" -> Found.Home
    "view_asset" -> query["id"]?.let(RemoteId::parse)?.let { Found.To(Route.Asset(it)) }
    "unsubscribe" -> Found.To(Route.NotificationSettings)
    else -> null
  }

  private fun route(uri: URI): Route? {
    if (uri.scheme?.lowercase() !in schemes) return null
    val query = query(uri.rawQuery)
    val id = query["id"]?.let(RemoteId::parse)
    return when (uri.authority?.lowercase()) {
      // A memory link without an id opens today's lane; with one that is no id it opens nothing.
      "memory" -> if ("id" !in query) Route.Memory() else id?.let { Route.Memory(it) }
      "asset" -> id?.let { asset(it, query["in"]) }
      "album" -> id?.let { Route.Album(it) }
      "space" -> id?.let { Route.Space(it) }
      // A space's person by its id there; a space that is no id opens nothing, since that id is no person of the viewer's.
      "people" -> id?.let { person -> if ("space" !in query) Route.Person(person) else query["space"]?.let(RemoteId::parse)?.let { Route.Person(person, it) } }
      "activity" -> query["albumId"]?.let(RemoteId::parse)?.let { Route.AlbumActivity(it) }
      "backup" -> Route.Backup
      // The Cleanup widget's queues open on their queue; any other name, or none, opens Cleanup.
      "cleanup" -> query["queue"]?.takeIf { it in CLEANUP_QUEUES }?.let { Route.CleanupQueue(it) } ?: Route.Cleanup
      "search" -> Route.Search(LIBRARY_SEARCH)
      else -> null
    }
  }

  /**
   * A widget's photo, among those of the collection it is from (`in=space:<id>`, `in=album:<id>`). One this version does not know is
   * the photo alone.
   */
  private fun asset(id: RemoteId, within: String?): Route.Asset {
    val of = within?.substringAfter(':', "")?.let(RemoteId::parse) ?: return Route.Asset(id)
    return when (within.substringBefore(':')) {
      "space" -> Route.Asset(id, space = of)
      "album" -> Route.Asset(id, album = of)
      else -> Route.Asset(id)
    }
  }

  /** The last of a repeated parameter wins, as in Dart's `Uri.queryParameters`. */
  private fun query(raw: String?): Map<String, String> =
    raw.orEmpty().split('&').filter { it.isNotEmpty() }.associate {
      decode(it.substringBefore('=')) to decode(it.substringAfter('=', ""))
    }

  private fun decode(text: String): String =
    try {
      URLDecoder.decode(text, "UTF-8")
    } catch (_: IllegalArgumentException) {
      text
    }
}
