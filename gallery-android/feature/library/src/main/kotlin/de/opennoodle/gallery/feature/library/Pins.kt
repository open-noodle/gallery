package de.opennoodle.gallery.feature.library

import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.Route
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * What the user pinned to the top of Library, in their order. Stored as text, one page each, so that one this
 * version cannot read is left out and not the whole row. A pin of something that is gone is kept and not shown: it may come back.
 */
object Pins {
  /** Before the user changed anything. */
  val Default: List<Route> = listOf(Route.Photos(PhotoList.Favorites))

  /** A row of more is not looked through any more. */
  const val MOST = 12

  fun read(saved: List<String>?): List<Route> = saved?.mapNotNull(::decode)?.filter(::isPinnable)?.distinct()?.take(MOST) ?: Default

  fun write(pins: List<Route>): List<String> = pins.map { json.encodeToString(Route.serializer(), it) }

  /**
   * [pins] written over [saved], `libraryPins` as it was: each pin as the text it was stored as ([texts]), a new one as this app writes it.
   * A text this app cannot read (another version's) stays, after the pin it followed; one that followed a pin now gone, after the pin
   * before that; one before every pin, first.
   */
  fun write(pins: List<Route>, over: List<String>, texts: Map<Route, String>): List<String> {
    val kept = pins.toSet()
    val leading = mutableListOf<String>()
    val after = HashMap<Route, MutableList<String>>()
    var last: Route? = null
    for (text in over) {
      val route = decode(text)
      if (route != null && isPinnable(route)) {
        if (route in kept) last = route
      } else {
        last?.let { after.getOrPut(it) { mutableListOf() } += text } ?: leading.add(text)
      }
    }
    return leading + pins.flatMap { route -> listOf(texts[route] ?: write(listOf(route)).single()) + after[route].orEmpty() }
  }

  /** The text each pin [saved] holds was stored as, the first where one is there twice. */
  fun texts(saved: List<String>): Map<Route, String> {
    val out = LinkedHashMap<Route, String>()
    for (text in saved) decode(text)?.let { out.putIfAbsent(it, text) }
    return out
  }

  /** Pages that are worth a place there: collections of photos, not settings or a single photo. */
  fun isPinnable(route: Route): Boolean = when (route) {
    is Route.Photos, is Route.DeviceAlbum, is Route.Partner, is Route.Album, is Route.Space, is Route.Person -> true
    else -> false
  }

  /** At the end. Nothing changes for one that is there already, or when the row is full. */
  fun add(pins: List<Route>, route: Route): List<Route> = if (route in pins || pins.size >= MOST || !isPinnable(route)) pins else pins + route

  fun remove(pins: List<Route>, route: Route): List<Route> = pins - route

  /** [by] places later, or earlier when negative, as far as the row goes. */
  fun move(pins: List<Route>, route: Route, by: Int): List<Route> {
    val from = pins.indexOf(route)
    if (from < 0) return pins
    val to = (from + by).coerceIn(0, pins.lastIndex)
    if (to == from) return pins
    return pins.toMutableList().apply { add(to, removeAt(from)) }
  }

  private fun decode(text: String): Route? = try {
    json.decodeFromString(Route.serializer(), text)
  } catch (_: SerializationException) {
    null
  } catch (_: IllegalArgumentException) {
    null
  }

  private val json = Json { ignoreUnknownKeys = true }
}
