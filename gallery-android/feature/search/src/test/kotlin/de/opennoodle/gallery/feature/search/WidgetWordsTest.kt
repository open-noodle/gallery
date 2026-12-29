package de.opennoodle.gallery.feature.search

import de.opennoodle.gallery.core.rest.search.AlbumFilter
import de.opennoodle.gallery.core.rest.search.Filters
import de.opennoodle.gallery.core.rest.search.MediaFilter
import de.opennoodle.gallery.core.rest.search.Options
import de.opennoodle.gallery.core.rest.search.SearchSymbol
import de.opennoodle.gallery.core.rest.search.SearchWidget
import de.opennoodle.gallery.core.rest.search.WidgetText
import org.junit.Assert.assertTrue
import org.junit.Test

/** The catalogue's words and symbols reach the screen: it names none of them itself. */
class WidgetWordsTest {
  @Test fun `every name, short name and token key of the catalogue has its words`() {
    val keys = SearchWidget.all.flatMap { widget ->
      val on = Filters(people = emptyList(), media = MediaFilter.Videos, album = AlbumFilter.NotInAlbum, favoritesOnly = true, archivedOnly = true, untagged = true, unidentifiedPeople = true)
      val also = Filters(media = MediaFilter.Photos, album = AlbumFilter.InAlbum)
      val tokens = (widget.tokens(on) + widget.tokens(also)).map { it.text } + widget.options(Options()).orEmpty().map { it.label }
      listOf(widget.name, widget.shortName) + tokens.filterIsInstance<WidgetText.Key>().map { it.key }
    }.toSet()
    val missing = keys - WIDGET_KEYS.keys
    assertTrue("no words for $missing", missing.isEmpty())
  }

  @Test fun `every symbol is drawn`() {
    for (symbol in SearchSymbol.entries) symbol.icon()
  }
}
