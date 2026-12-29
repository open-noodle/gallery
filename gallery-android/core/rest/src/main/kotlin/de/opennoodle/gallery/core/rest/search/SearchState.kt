package de.opennoodle.gallery.core.rest.search

import kotlinx.serialization.Serializable
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

// What one screen's search asks (`search_state.model.dart`): the filters, a text query or a reference photo, and the order. The
// screen's own scope is never in here (SearchScope). Saved as it is, so search comes back after the process was ended.

enum class MediaFilter { All, Photos, Videos }

enum class AlbumFilter { Any, InAlbum, NotInAlbum }

enum class QuickRange { Today, ThisWeek, ThisMonth, ThisYear }

/**
 * A person as the server named it for this scope: [filterId] goes out, never an answer's `id`. The profile routes the face, so a
 * space's person never reaches the owner's endpoint.
 */
@Serializable
data class PersonPick(
  val filterId: String,
  val name: String,
  val profileId: String? = null,
  val profileType: String? = null,
  val profileSpaceId: String? = null,
)

@Serializable
data class TagPick(val id: String, val value: String)

/** One place at a time: a whole country, or a city of it. */
@Serializable
data class PlacePick(val country: String? = null, val state: String? = null, val city: String? = null)

/** A make alone is "any of that make". */
@Serializable
data class CameraPick(val make: String, val model: String? = null)

/** Written in the photo, in the file name, in the description: all three may be set. */
@Serializable
data class TextFilters(val ocr: String? = null, val fileName: String? = null, val description: String? = null) {
  val isEmpty: Boolean get() = ocr.isNullOrBlank() && fileName.isNullOrBlank() && description.isNullOrBlank()
}

/** Calendar days, both included, as the user chose them. Either end may be open. */
data class DayRange(val first: LocalDate?, val last: LocalDate?)

/** One period at a time: setting one replaces the other. */
@Serializable
sealed interface DateFilter {
  @Serializable
  data class Year(val year: Int) : DateFilter

  @Serializable
  data class Month(val year: Int, val month: Int) : DateFilter

  /** Typed in the field: `2020s`. */
  @Serializable
  data class Decade(val start: Int) : DateFilter

  @Serializable
  data class Quick(val range: QuickRange) : DateFilter

  /** From and To; at least one is set. Days since 1970. */
  @Serializable
  data class Custom(val from: Long? = null, val to: Long? = null) : DateFilter

  /** The days this covers. Quick ranges end today. */
  fun resolve(today: LocalDate): DayRange = when (this) {
    is Year -> DayRange(LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31))
    is Month -> LocalDate.of(year, month, 1).let { DayRange(it, it.with(TemporalAdjusters.lastDayOfMonth())) }
    is Decade -> DayRange(LocalDate.of(start, 1, 1), LocalDate.of(start + 9, 12, 31))
    is Quick -> when (range) {
      QuickRange.Today -> DayRange(today, today)
      QuickRange.ThisWeek -> DayRange(today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)), today)
      QuickRange.ThisMonth -> DayRange(today.withDayOfMonth(1), today)
      QuickRange.ThisYear -> DayRange(today.withDayOfYear(1), today)
    }
    is Custom -> DayRange(from?.let(LocalDate::ofEpochDay), to?.let(LocalDate::ofEpochDay))
  }
}

/**
 * Everything, the viewer's own favorites, or those and the ones members share with the viewer in a space
 * (specs/2026-12-05-shared-favorites-design.md).
 */
enum class FavoritesFilter { All, Mine, Shared }

@Serializable
data class Filters(
  val people: List<PersonPick> = emptyList(),
  val tags: List<TagPick> = emptyList(),
  val untagged: Boolean = false,
  val place: PlacePick? = null,
  val camera: CameraPick? = null,
  /** At least this many stars. */
  val minRating: Int? = null,
  val media: MediaFilter = MediaFilter.All,
  val favoritesOnly: Boolean = false,
  /** With [favoritesOnly]: also those members share. Set through [favorites]; only a page that offers them asks for them. */
  val sharedFavorites: Boolean = false,
  val album: AlbumFilter = AlbumFilter.Any,
  val archivedOnly: Boolean = false,
  val text: TextFilters = TextFilters(),
  val date: DateFilter? = null,
  /** Photos with a face the viewer has no name for. */
  val unidentifiedPeople: Boolean = false,
) {
  val isEmpty: Boolean get() = this == Filters()

  val favorites: FavoritesFilter
    get() = when {
      !favoritesOnly -> FavoritesFilter.All
      sharedFavorites && !archivedOnly -> FavoritesFilter.Shared
      else -> FavoritesFilter.Mine
    }

  /** Shared favorites live on the timeline, which [archivedOnly] leaves: of the two, the one chosen last holds. */
  fun favorites(choice: FavoritesFilter) = copy(
    favoritesOnly = choice != FavoritesFilter.All, sharedFavorites = choice == FavoritesFilter.Shared,
    archivedOnly = archivedOnly && choice != FavoritesFilter.Shared,
  )

  fun archivedOnly(on: Boolean) = copy(archivedOnly = on, sharedFavorites = sharedFavorites && !on)
}

/** A text query or a reference photo, never both. */
@Serializable
sealed interface Query {
  @Serializable
  data object None : Query

  @Serializable
  data class Text(val text: String) : Query

  @Serializable
  data class SimilarTo(val assetId: String) : Query
}

/**
 * The rules today's search applies (`search_state.notifier.dart`): a new text query starts at Relevance; a reference photo sets
 * Photos only and Relevance; the two replace each other; a tag turns Untagged off and the other way round. Every change returns a
 * new state.
 */
@Serializable
data class SearchState(val filters: Filters = Filters(), val query: Query = Query.None, val order: SearchOrder = SearchOrder.Newest) {
  val isQueryMode: Boolean get() = query != Query.None
  val isEmpty: Boolean get() = filters.isEmpty && !isQueryMode

  private fun with(filters: Filters) = copy(filters = filters)

  /**
   * Enter on plain text. Another query starts over at Relevance; an empty one clears the query. Text that starts with one of typing's
   * prefixes (`@ # / >`) is not a query: nothing changes.
   */
  fun submit(text: String): SearchState {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return clearQuery()
    if (trimmed[0] in PREFIXES) return this
    if (query == Query.Text(trimmed)) return this
    return copy(query = Query.Text(trimmed), order = SearchOrder.Relevance)
  }

  fun similarTo(assetId: String) = copy(query = Query.SimilarTo(assetId), filters = filters.copy(media = MediaFilter.Photos), order = SearchOrder.Relevance)

  /** Relevance means nothing without a query; a reference photo takes the Photos only it brought. */
  fun clearQuery() = copy(
    query = Query.None,
    order = if (order == SearchOrder.Relevance) SearchOrder.Newest else order,
    filters = if (query is Query.SimilarTo && filters.media == MediaFilter.Photos) filters.copy(media = MediaFilter.All) else filters,
  )

  fun order(order: SearchOrder) = if (order == SearchOrder.Relevance && !isQueryMode) this else copy(order = order)

  fun togglePerson(person: PersonPick): SearchState {
    val people = filters.people
    return with(filters.copy(people = if (people.any { it.filterId == person.filterId }) people.filter { it.filterId != person.filterId } else people + person))
  }

  fun clearPeople() = with(filters.copy(people = emptyList()))

  fun toggleTag(tag: TagPick): SearchState {
    val tags = filters.tags
    return with(filters.copy(tags = if (tags.any { it.id == tag.id }) tags.filter { it.id != tag.id } else tags + tag, untagged = false))
  }

  fun clearTags() = with(filters.copy(tags = emptyList()))

  fun untagged(on: Boolean) = with(filters.copy(untagged = on, tags = if (on) emptyList() else filters.tags))

  fun place(place: PlacePick?) = with(filters.copy(place = place))

  fun camera(camera: CameraPick?) = with(filters.copy(camera = camera))

  fun minRating(rating: Int?) = with(filters.copy(minRating = rating))

  fun media(media: MediaFilter) = with(filters.copy(media = media))

  fun favoritesOnly(on: Boolean) = favorites(if (on) FavoritesFilter.Mine else FavoritesFilter.All)

  fun favorites(choice: FavoritesFilter) = with(filters.favorites(choice))

  fun album(album: AlbumFilter) = with(filters.copy(album = album))

  fun archivedOnly(on: Boolean) = with(filters.archivedOnly(on))

  fun unidentifiedPeople(on: Boolean) = with(filters.copy(unidentifiedPeople = on))

  fun text(text: TextFilters) = with(filters.copy(text = text))

  fun date(date: DateFilter?) = with(filters.copy(date = date))

  /** What [scope] offers of it: favorites members share are the viewer's own where the page has no such choice. */
  fun fitted(scope: SearchScope) =
    if (!scope.offersSharedFavorites && filters.favorites == FavoritesFilter.Shared) favorites(FavoritesFilter.Mine) else this

  /** Clear all: every filter and the query. */
  fun cleared() = SearchState()

  companion object {
    /** What typing reads as a prefix, never as a query. */
    const val PREFIXES = "@#/>"
  }
}
