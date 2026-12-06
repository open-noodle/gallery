package de.opennoodle.gallery.feature.search

import de.opennoodle.gallery.core.rest.search.AlbumFilter
import de.opennoodle.gallery.core.rest.search.DateFilter
import de.opennoodle.gallery.core.rest.search.MediaFilter
import de.opennoodle.gallery.core.rest.search.QuickRange
import de.opennoodle.gallery.core.rest.search.SearchOrder
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.WordsIn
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
  val photoOrVideo get() = s.get(S.search_mode_photo_or_video)
  val rating get() = s.get(S.filter_sheet_deep_rating_section)
  val camera get() = s.get(S.camera)
  val albums get() = s.get(S.albums)
  val text get() = s.get(S.filter_text)
  val archived get() = s.get(S.filter_sheet_archived)
  val untagged get() = s.get(S.untagged)

  /** The field's placeholder on a page (search spec 4.7, table 1). With photos selected: what can be done with them. */
  fun hint(scope: SearchScope, hasQuery: Boolean = false, selected: Int = 0): String = when {
    selected > 0 -> s.get(S.search_or_act_on, "count" to selected)
    hasQuery -> s.get(S.search_mode_field_hint)
    scope is SearchScope.Photos -> s.get(S.search_mode_field_hint_in, "name" to s.get(S.library))
    scope is SearchScope.Album || scope is SearchScope.SpaceAlbum || scope is SearchScope.Space -> s.get(S.search_here)
    scope is SearchScope.Place -> s.get(S.search_mode_field_hint_in, "name" to scope.city)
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
   * What the count in the header says (iOS 21b): "Searching…" while busy; "412 photos" in the Library or with nothing set, else
   * "38 matches"; with " · Months" outside All. Null total: not known yet.
   */
  fun count(busy: Boolean, total: Int?, scope: SearchScope, state: SearchState, grouping: String?): String {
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
      Extra.Favorites -> s.get(S.search_mode_favorites_only)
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

  val noMatches get() = s.get(S.search_mode_no_matches)
  val emptyAccount get() = s.get(S.no_results)
  val needsServer get() = s.get(S.search_mode_needs_server)
  val failed get() = s.get(S.search_mode_failed)
  val retry get() = s.get(S.retry)
}
