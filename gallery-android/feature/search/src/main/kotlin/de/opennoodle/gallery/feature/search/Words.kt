package de.opennoodle.gallery.feature.search

import de.opennoodle.gallery.core.api.TagEntry
import de.opennoodle.gallery.core.rest.search.AlbumFilter
import de.opennoodle.gallery.core.rest.search.DateFilter
import de.opennoodle.gallery.core.rest.search.FavoritesFilter
import de.opennoodle.gallery.core.rest.search.MediaFilter
import de.opennoodle.gallery.core.rest.search.QuickRange
import de.opennoodle.gallery.core.rest.search.SearchOrder
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.TypingText
import de.opennoodle.gallery.core.rest.search.WidgetSize
import de.opennoodle.gallery.core.rest.search.WidgetText
import de.opennoodle.gallery.core.rest.search.WordsIn
import android.icu.text.ListFormatter
import java.text.NumberFormat
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle

/** The words search shows, from the shared translations: the same keys as the Flutter app's search wherever there is one. */
@androidx.compose.runtime.Stable
internal class Words(private val s: Strings) {
  private val locale = s.locale.locale
  private val day = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)

  val people get() = s.get(S.people)
  val `when` get() = s.get(S.`when`)
  val places get() = s.get(S.places)
  val tags get() = s.get(S.tags)
  val filters get() = s.get(S.filters)
  val clearAll get() = s.get(S.clear_all)
  val searching get() = s.get(S.search_mode_searching)
  val favorites get() = s.get(S.favorites)
  val rating get() = s.get(S.filter_sheet_deep_rating_section)
  val camera get() = s.get(S.camera)
  val albums get() = s.get(S.albums)
  val text get() = s.get(S.filter_text)
  val archived get() = s.get(S.filter_sheet_archived)
  val untagged get() = s.get(S.untagged)

  /** The field's placeholder on a page. With photos selected: what can be done with them. */
  fun hint(scope: SearchScope, hasQuery: Boolean = false, selected: Int = 0): String = when {
    selected > 0 -> s.get(S.search_or_act_on, "count" to selected)
    hasQuery -> s.get(S.search_mode_field_hint)
    scope is SearchScope.Photos -> s.get(S.search_mode_field_hint_in, "name" to s.get(S.library))
    scope is SearchScope.Album || scope is SearchScope.SpaceAlbum || scope is SearchScope.Space -> s.get(S.search_here)
    scope is SearchScope.Place -> s.get(S.search_mode_field_hint_in, "name" to scope.city)
    scope is SearchScope.Tag -> s.get(S.search_mode_field_hint_in, "name" to TagEntry.nameOf(scope.path))
    scope is SearchScope.PersonalPerson || scope is SearchScope.SpacePerson ->
      scope.name?.takeIf { it.isNotBlank() }?.let { s.get(S.search_mode_field_hint_person, "name" to it) } ?: s.get(S.search_mode_field_hint_person_unnamed)
    scope is SearchScope.Favorites -> s.get(S.search_mode_field_hint_favorites)
    scope is SearchScope.Archive -> s.get(S.search_mode_field_hint_archive)
    scope is SearchScope.Videos -> s.get(S.search_mode_field_hint_videos)
    scope is SearchScope.RecentlyAdded -> s.get(S.search_mode_field_hint_recently_added)
    scope is SearchScope.RecentlyTaken -> s.get(S.search_mode_field_hint_recently_taken)
    else -> s.get(S.search_mode_field_hint)
  }

  /**
   * What the count in the header says: "Searching…" while busy; "412 photos" in the Library or with nothing set, else
   * "38 matches"; with " · Months" outside All. Null total: not known yet. [failed]: the answer failed, which no word of waiting
   * hides: "Couldn't search".
   */
  fun count(busy: Boolean, total: Int?, scope: SearchScope, state: SearchState, grouping: String?, failed: Boolean = false): String {
    if (failed) return s.get(S.search_mode_failed)
    if (busy || total == null) return searching
    val count = if (scope is SearchScope.Photos || state.isEmpty) s.get(S.memory_assets_count, "count" to total) else s.get(S.search_mode_total_matches, "count" to total)
    return grouping?.let { s.get(S.search_count_grouping, "count" to count, "grouping" to it) } ?: count
  }

  val show get() = s.get(S.search_show)
  val sortTitle get() = s.get(S.search_sort_title)
  val sortedByRelevance get() = s.get(S.search_sorted_by_relevance)
  val clearFilters get() = s.get(S.filter_sheet_clear_filters)
  val zeroResults get() = s.get(S.filter_sheet_zero_results)
  val cannotRead get() = s.get(S.timeline_failed_title)
  val close get() = s.get(S.close)

  fun quick(range: QuickRange) = s.get(
    when (range) {
      QuickRange.Today -> S.filter_sheet_when_today
      QuickRange.ThisWeek -> S.filter_sheet_when_week
      QuickRange.ThisMonth -> S.filter_sheet_when_month
      QuickRange.ThisYear -> S.filter_sheet_when_year
    },
  )

  fun month(year: Int, month: Int): String = YearMonth.of(year, month).let { "${it.month.getDisplayName(TextStyle.SHORT_STANDALONE, locale)} $year" }

  fun monthName(month: Int): String = java.time.Month.of(month).getDisplayName(TextStyle.SHORT_STANDALONE, locale)

  /** Twelve names of months in the language shown, for what typing offers. */
  val monthNames: List<String> get() = (1..12).map { java.time.Month.of(it).getDisplayName(TextStyle.FULL_STANDALONE, locale) }

  fun date(filter: DateFilter): String = when (filter) {
    is DateFilter.Year -> filter.year.toString()
    is DateFilter.Month -> month(filter.year, filter.month)
    is DateFilter.Decade -> "${filter.start}s"
    is DateFilter.Quick -> quick(filter.range)
    is DateFilter.Custom -> {
      val from = filter.from?.let { day.format(LocalDate.ofEpochDay(it)) }
      val to = filter.to?.let { day.format(LocalDate.ofEpochDay(it)) }
      when {
        from != null && to != null -> s.get(S.search_filter_date_interval, "start" to from, "end" to to)
        from != null -> s.get(S.search_filter_date_since, "date" to from)
        to != null -> s.get(S.search_filter_date_until, "date" to to)
        else -> s.get(S.date_range)
      }
    }
  }

  fun day(epochDay: Long): String = day.format(LocalDate.ofEpochDay(epochDay))

  fun extra(extra: Extra, state: SearchState): String {
    val f = state.filters
    return when (extra) {
      Extra.Favorites -> s.get(if (f.favorites == FavoritesFilter.Shared) S.filter_shared_favorites else S.search_mode_favorites_only)
      Extra.MediaType -> media(f.media)
      Extra.Rating -> s.get(S.filter_chip_rating, "rating" to (f.minRating ?: 0))
      Extra.Camera -> f.camera?.let { it.model ?: s.get(S.search_mode_camera_any, "make" to it.make) }.orEmpty()
      Extra.Album -> album(f.album)
      Extra.Text -> listOfNotNull(f.text.ocr, f.text.fileName, f.text.description).filter { it.isNotBlank() }.joinToString(" · ") { "“$it”" }
      Extra.DateRange -> f.date?.let(::date).orEmpty()
      Extra.Archived -> s.get(S.search_mode_archived_only)
      Extra.Untagged -> s.get(S.search_mode_untagged_only)
    }
  }

  fun media(media: MediaFilter) = when (media) {
    MediaFilter.All -> s.get(S.all)
    MediaFilter.Photos -> s.get(S.filter_sheet_media_photos)
    MediaFilter.Videos -> s.get(S.filter_sheet_media_videos)
  }

  fun album(album: AlbumFilter) = when (album) {
    AlbumFilter.Any -> s.get(S.search_mode_albums_any)
    AlbumFilter.InAlbum -> s.get(S.filter_has_album)
    AlbumFilter.NotInAlbum -> s.get(S.filter_has_no_album)
  }

  fun order(order: SearchOrder) = when (order) {
    SearchOrder.Newest -> s.get(S.search_sort_newest)
    SearchOrder.Oldest -> s.get(S.search_sort_oldest)
    SearchOrder.Relevance -> s.get(S.search_sort_relevance)
  }

  fun where(where: WordsIn) = when (where) {
    WordsIn.Photo -> s.get(S.search_mode_text_ocr)
    WordsIn.FileName -> s.get(S.file_name_text)
    WordsIn.Description -> s.get(S.description)
  }

  fun total(count: Int, query: Boolean) = if (query) s.get(S.search_mode_total_matches, "count" to count) else s.get(S.search_mode_total_all, "count" to count)

  fun remove(label: String) = s.get(S.filter_remove_chip, "label" to label)

  /** A catalogue's string key ([SearchWidget.name], a [WidgetText.Key]) in words; a key it does not know, as it is. */
  fun key(key: String): String = WIDGET_KEYS[key]?.let { s.get(it) } ?: key

  fun text(text: WidgetText): String = when (text) {
    is WidgetText.Verbatim -> text.text
    is WidgetText.Key -> key(text.key)
    is WidgetText.Stars -> s.get(S.filter_chip_rating, "rating" to text.stars)
    is WidgetText.Date -> date(text.date)
  }

  /** A string key typing names ([TypingText], a prefix's label, a scope's word) in words; one it does not know, as it is. */
  fun typingKey(key: String): String = TYPING_KEYS[key]?.let { s.get(it) } ?: key(key)

  /** What a row or a section of the typing panel says. */
  fun typing(text: TypingText): String = when (text) {
    is TypingText.Plain -> typingText(text.text)
    is TypingText.Joined -> text.texts.joinToString(" · ") { typingText(it) }
    is TypingText.Counted -> TYPING_KEYS[text.key]?.let { s.get(it, "count" to text.count) } ?: text.key
    is TypingText.LooksLike -> s.get(S.search_mode_smart_search, "query" to text.text)
    is TypingText.BackTo -> s.get(S.search_back_to, "name" to typingText(text.name))
    is TypingText.Named -> TYPING_KEYS[text.key]?.let { s.get(it, "name" to text.name) } ?: text.key
  }

  internal fun typingText(text: WidgetText): String = if (text is WidgetText.Key) typingKey(text.key) else text(text)

  val returnHint get() = s.get(S.search_return_hint)
  val hideKeyboard get() = s.get(S.search_hide_keyboard)
  val searchInIt get() = s.get(S.search_in_it)
  val searchingHere get() = s.get(S.search_searching_here)
  val back get() = s.get(S.back)
  val similarTo get() = s.get(S.search_mode_similar_to)
  val create get() = s.get(S.create)

  fun addCount(count: Int) = s.get(S.search_add_count, "count" to count)

  /** "Add all 6,000 results?". */
  fun addAllAsk(count: Int) = s.get(S.search_add_all_ask, "count" to count)

  val add: String get() = s.get(S.add)

  /** "12 selected", in the count's place while photos are selected. */
  fun selected(count: Int) = s.get(S.selected_count, "count" to count)

  /** What a move left behind, said briefly: "Anna isn't in this space". An unnamed person is "Unknown". */
  fun dropped(dropped: SearchDropped): String {
    val names = ListFormatter.getInstance(locale).format(dropped.names.map { it.ifBlank { s.get(S.unknown) } })
    val key = when (dropped.into) {
      is SearchScope.Space, is SearchScope.SpacePerson -> S.search_not_in_space
      is SearchScope.Album, is SearchScope.SpaceAlbum -> S.search_not_in_album
      is SearchScope.Photos -> S.search_not_in_library
      else -> S.search_not_searched_here
    }
    return s.get(key, "count" to dropped.names.size, "names" to names)
  }

  /** The scope pill's name: the page's own name, else what it is. */
  fun scopeName(scope: SearchScope, name: String?): String = name?.takeIf { it.isNotBlank() } ?: when (scope) {
    is SearchScope.Space -> s.get(S.spaces_space)
    else -> s.get(S.album)
  }

  /** A widget's values, for TalkBack: "Anna and Ben". */
  fun values(values: List<WidgetText>): String =
    if (values.isEmpty()) "" else ListFormatter.getInstance(locale).format(values.map(::text))

  /** A count as the language writes it; nothing where the server does not count. */
  fun number(count: Int?): String = count?.let { NumberFormat.getIntegerInstance(locale).format(it) }.orEmpty()

  fun person(name: String) = name.ifBlank { s.get(S.cmdk_unnamed_person) }

  val activeCount: (Int) -> String get() = { s.get(S.active_count, "count" to it) }
  val moveEarlier get() = s.get(S.library_move_earlier)
  val moveLater get() = s.get(S.library_move_later)
  val moveToStart get() = s.get(S.search_edit_move_to_start)
  val moveToEnd get() = s.get(S.search_edit_move_to_end)
  val removeWord get() = s.get(S.remove)

  /** "Medium · 4×2", on the columns it is drawn on (edit mode's size label and the Size menu). */
  fun sizeLabel(size: WidgetSize, columns: Int): String = sized(S.search_edit_size_label, size, columns)

  /** "Medium, 4 by 2", for TalkBack. */
  fun sizeSpoken(size: WidgetSize, columns: Int): String = sized(S.search_edit_size_value, size, columns)

  private fun sized(key: de.opennoodle.gallery.ui.design.strings.StringKey, size: WidgetSize, columns: Int): String {
    val (c, r) = size.span(columns)
    return s.get(key, "size" to s.get(sizeName(size)), "columns" to c, "rows" to r)
  }

  private fun sizeName(size: WidgetSize) = when (size) {
    WidgetSize.Tile -> S.search_widget_size_tile
    WidgetSize.Strip -> S.search_widget_size_strip
    WidgetSize.Small -> S.search_widget_size_small
    WidgetSize.Row -> S.search_widget_size_row
    WidgetSize.Medium -> S.search_widget_size_medium
    WidgetSize.Large -> S.search_widget_size_large
  }

  /** "People, position 3 of 11", after a move. */
  fun position(name: String, at: de.opennoodle.gallery.core.rest.search.SearchLayout.Position) =
    s.get(S.search_edit_position, "name" to name, "index" to at.index, "count" to at.count)
  val editFilters get() = s.get(S.search_edit_filters)
  val clear get() = s.get(S.clear)
  val recent get() = s.get(S.recent)
  val all get() = s.get(S.all)
  val pets get() = s.get(S.pets)
  val noResults get() = s.get(S.no_results)
  val fixedPerson get() = s.get(S.search_mode_person_fixed)
  val optionsFailed get() = s.get(S.search_mode_options_failed)

  val noMatches get() = s.get(S.search_mode_no_matches)
  val needsServer get() = s.get(S.search_mode_needs_server)
  val failed get() = s.get(S.search_mode_failed)
  val retry get() = s.get(S.retry)
}

/**
 * The string keys the widget catalogue names ([de.opennoodle.gallery.core.rest.search.SearchWidget.name], `shortName` and its
 * tokens' [WidgetText.Key]s), so its words come from the shared translations. The catalogue test checks every one is here.
 */
internal val WIDGET_KEYS: Map<String, de.opennoodle.gallery.ui.design.strings.StringKey> by lazy {
  mapOf(
    "people" to S.people, "when" to S.`when`, "places" to S.places, "favorites" to S.favorites, "search_mode_photo_or_video" to S.search_mode_photo_or_video,
    "media_type" to S.media_type, "archived" to S.archived, "rating" to S.rating, "filter_sheet_deep_rating_section" to S.filter_sheet_deep_rating_section,
    "tags" to S.tags, "camera" to S.camera, "filter_text" to S.filter_text, "albums" to S.albums, "untagged" to S.untagged,
    "filter_sheet_media_videos" to S.filter_sheet_media_videos, "filter_sheet_media_photos" to S.filter_sheet_media_photos,
    "filter_shared_favorites" to S.filter_shared_favorites, "search_mode_favorites_mine" to S.search_mode_favorites_mine,
    "search_mode_favorites_shared" to S.search_mode_favorites_shared,
    "filter_has_no_album" to S.filter_has_no_album, "filter_has_album" to S.filter_has_album,
  )
}

/**
 * The string keys typing names: its sections, rows and actions ([de.opennoodle.gallery.core.rest.search.TypingRegistry],
 * [de.opennoodle.gallery.core.rest.search.TypingAction]), its prefixes' labels and the scopes' words. The typing words test checks
 * every one the registry and the actions name is here.
 */
internal val TYPING_KEYS: Map<String, de.opennoodle.gallery.ui.design.strings.StringKey> by lazy {
  mapOf(
    "selected_count" to S.selected_count, "search_more_actions" to S.search_more_actions, "recent" to S.recent,
    "search_recently_opened" to S.search_recently_opened, "search_top_hit" to S.search_top_hit, "filters" to S.filters,
    "search_keeping_filters" to S.search_keeping_filters, "library" to S.library, "search_all_your_photos" to S.search_all_your_photos,
    "search_albums_and_spaces_title" to S.search_albums_and_spaces_title, "actions" to S.actions, "search_go_to" to S.search_go_to,
    "search_add_photos_to" to S.search_add_photos_to, "search_new_album" to S.search_new_album, "search_new_album_named" to S.search_new_album_named,
    "search_with_photos" to S.search_with_photos, "new_album" to S.new_album, "album_name" to S.album_name, "search_album_exists" to S.search_album_exists,
    "people" to S.people, "tags" to S.tags, "albums" to S.albums, "search_kind_album" to S.search_kind_album, "search_kind_space" to S.search_kind_space,
    "search_add_to_album" to S.search_add_to_album, "create_album" to S.create_album, "search_add_to_space" to S.search_add_to_space,
    "search_select_all" to S.search_select_all, "search_add_all_to_album" to S.search_add_all_to_album, "search_new_album_from" to S.search_new_album_from,
    "search_slideshow_of_these" to S.search_slideshow_of_these, "settings" to S.settings, "trash" to S.trash, "backup" to S.backup, "map" to S.map,
    "places" to S.places, "favorites" to S.favorites, "archive" to S.archive, "album" to S.album, "spaces_space" to S.spaces_space, "videos" to S.videos,
    "recently_added" to S.recently_added, "recently_taken" to S.recently_taken, "search_mode_file_name_search" to S.search_mode_file_name_search,
  )
}
