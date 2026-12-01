package de.opennoodle.gallery.core.model

import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder

sealed interface DeepLink {
  data class Open(val route: Route) : DeepLink

  /** Sign in first, then go to [route]. */
  data class NeedsSession(val route: Route) : DeepLink

  data object Unsupported : DeepLink
}

/**
 * Same links as the Flutter app's `DeepLinkService.handleScheme`: the destination is the URI's host, its id a query
 * parameter. Whether the id exists is for the destination to find out.
 */
object DeepLinkParser {
  private val schemes = setOf("immich", "noodle-gallery")

  fun parse(link: String, signedIn: Boolean): DeepLink {
    val route = route(link) ?: return DeepLink.Unsupported
    return if (signedIn) DeepLink.Open(route) else DeepLink.NeedsSession(route)
  }

  private fun route(link: String): Route? {
    val uri = try {
      URI(link)
    } catch (_: URISyntaxException) {
      return null
    }
    if (uri.scheme?.lowercase() !in schemes) return null
    val query = query(uri.rawQuery)
    val id = query["id"]?.let(RemoteId::parse)
    return when (uri.authority?.lowercase()) {
      // A memory link without an id opens today's lane; with one that is no id it opens nothing.
      "memory" -> if ("id" !in query) Route.Memory() else id?.let { Route.Memory(it) }
      "asset" -> id?.let { Route.Asset(it) }
      "album" -> id?.let { Route.Album(it) }
      "space" -> id?.let { Route.Space(it) }
      "people" -> id?.let { Route.Person(it) }
      "activity" -> query["albumId"]?.let(RemoteId::parse)?.let { Route.AlbumActivity(it) }
      else -> null
    }
  }

  /** The last of a repeated parameter wins, as in Dart's `Uri.queryParameters`. */
  private fun query(raw: String?): Map<String, String> =
    raw.orEmpty().split('&').filter { it.isNotEmpty() }.associate {
      decode(it.substringBefore('=')) to decode(it.substringAfter('=', ""))
    }

  private fun decode(text: String): String =
    try {
      URLDecoder.decode(text, Charsets.UTF_8)
    } catch (_: IllegalArgumentException) {
      text
    }
}
