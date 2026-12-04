package de.opennoodle.gallery.feature.library

import de.opennoodle.gallery.core.model.Route
import java.text.Normalizer

/** The sections of what may be pinned, in their order (the iOS app's `PinGroup`). A page of its own (a list) is one of [Pages]. */
enum class PinGroup {
  Pages, Albums, Spaces, People, Partners, Device;

  companion object {
    fun of(route: Route): PinGroup = when (route) {
      is Route.Album, is Route.SpaceAlbum -> Albums
      is Route.Space -> Spaces
      is Route.Person -> People
      is Route.Partner -> Partners
      is Route.DeviceAlbum -> Device
      else -> Pages
    }

    /**
     * Those whose name holds [query] (any case and accents; blank is all), in sections in this order, each in the order given; a
     * section with none is left out.
     */
    fun sections(candidates: List<Pair<Route, String>>, query: String): List<Pair<PinGroup, List<Pair<Route, String>>>> {
      val wanted = plain(query.trim())
      val kept = if (wanted.isEmpty()) candidates else candidates.filter { plain(it.second).contains(wanted) }
      val grouped = kept.groupBy { of(it.first) }
      return entries.mapNotNull { group -> grouped[group]?.let { group to it } }
    }

    private val marks = Regex("\\p{Mn}+")

    private fun plain(text: String) = marks.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "").lowercase()
  }
}
