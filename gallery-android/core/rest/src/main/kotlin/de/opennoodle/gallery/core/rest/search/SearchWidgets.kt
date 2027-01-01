package de.opennoodle.gallery.core.rest.search

// The widget catalogue: every filter is one `SearchWidget`, and everything that shows filters (the
// quick bar, the Filters page, edit mode, the field's tokens, the Filters button's badge, "nothing matches", typing's Filters
// section, `searchLayout`) iterates `SearchWidgetId.entries` and never names a widget. Ported from the iOS build's
// `CoreModel/Search/SearchWidgets.swift`.
//
// Adding a widget touches five things: a `Filters` field (decoded with a default when missing), its `paramsOf` mapping, its
// `SearchAvailability`/`Options` list if it has counts, the descriptor below and any custom views, and its strings in English and
// the nine locales.

/** The names `searchLayout` stores. Its only exhaustive `when` is [descriptor]; the order is the first-run layout. */
enum class SearchWidgetId(val wire: String) {
  People("people"),
  When("when"),
  Places("places"),
  Favorites("favorites"),
  MediaType("mediaType"),
  Archived("archived"),
  Rating("rating"),
  Tags("tags"),
  Camera("camera"),
  Text("text"),
  Albums("albums"),
  Untagged("untagged"),
  UnidentifiedPeople("unidentifiedPeople"),
  ;

  val descriptor: SearchWidget
    get() = when (this) {
      People -> Catalogue.people
      When -> Catalogue.whenWidget
      Places -> Catalogue.places
      Favorites -> Catalogue.favorites
      MediaType -> Catalogue.mediaType
      Archived -> Catalogue.archived
      Rating -> Catalogue.rating
      Tags -> Catalogue.tags
      Camera -> Catalogue.camera
      Text -> Catalogue.text
      Albums -> Catalogue.albums
      Untagged -> Catalogue.untagged
      UnidentifiedPeople -> Catalogue.unidentifiedPeople
    }

  companion object {
    /** Null for a name this version does not know: a newer app wrote it. */
    fun of(wire: String): SearchWidgetId? = entries.firstOrNull { it.wire == wire }
  }
}

/** A closed set: a new size would touch the resizer, the size labels and the reflow. [columns] × [rows] of the 4-column grid. */
enum class WidgetSize(val wire: String, val columns: Int, val rows: Int) {
  Tile("tile", 1, 1),
  Strip("strip", 2, 1),
  Small("small", 2, 2),
  Row("row", 4, 1),
  Medium("medium", 4, 2),
  Large("large", 4, 4),
  ;

  val area: Int get() = columns * rows

  /** Its name's string key: "Medium" of "Medium · 4×2". */
  val nameKey: String get() = "search_widget_size_$wire"

  /**
   * Columns × rows on a grid of [grid] columns: four, or two at large text, where Tile is 1×1, Strip and Row 2×1, Small and Medium
   * 2×2, Large 2×4. The stored size stays what it is.
   */
  fun span(grid: Int): Pair<Int, Int> {
    if (grid >= 4) return columns to rows
    return when (this) {
      Tile -> 1 to 1
      Strip, Row -> minOf(2, grid) to 1
      Small, Medium -> minOf(2, grid) to 2
      Large -> minOf(2, grid) to 4
    }
  }

  /** How far apart two sizes are for the resize handle: √(Δcolumns² + Δrows²). */
  fun distance(other: WidgetSize): Double {
    val dc = (columns - other.columns).toDouble()
    val dr = (rows - other.rows).toDouble()
    return Math.sqrt(dc * dc + dr * dr)
  }

  companion object {
    fun of(wire: String): WidgetSize? = entries.firstOrNull { it.wire == wire }
  }
}

/** The symbols search draws, by `ui/design`'s `Icons.kt`. A descriptor names only these. */
enum class SearchSymbol {
  Person, PersonQuestion, Pets, CalendarToday, LocationOn, Sell, LabelOff, PhotoCamera, Star, StarFilled, Favorite, FavoriteFilled, Archive, Image,
  Videocam, PhotoAlbum, Spaces, DocumentScanner,
}

/** What a widget, an option or a token says, for the screen to put in words. The model has no strings. */
sealed interface WidgetText {
  /** A name from the library, shown as it is. */
  data class Verbatim(val text: String) : WidgetText

  /** A string key of `i18n`. */
  data class Key(val key: String) : WidgetText

  /** At least this many stars. */
  data class Stars(val stars: Int) : WidgetText

  data class Date(val date: DateFilter) : WidgetText
}

/** Whose face a person option or token shows: the profile routes it, so a space's person never reaches the owner's endpoint. */
data class PersonFace(val id: String, val type: String? = null, val spaceId: String? = null)

/** One choice of a list widget. [parent] is the option it belongs to, by id: a city's country, a model's make. */
data class WidgetOption(
  val id: String,
  val label: WidgetText,
  /** Null from a server that does not count. */
  val count: Int? = null,
  val face: PersonFace? = null,
  /** Where the option has its own symbol: a pet's paw, a video. */
  val symbol: SearchSymbol? = null,
  val parent: String? = null,
) {
  /** A verbatim label as it reads. */
  val name: String get() = (label as? WidgetText.Verbatim)?.text.orEmpty()
}

/** One active value in the field: removable on its own. [id] says which value: a person's filter id, a tag's id, a text's input. */
data class FieldToken(val widget: SearchWidgetId, val id: String, val text: WidgetText, val face: PersonFace? = null)

/** Whether a widget shows on a page: hidden, greyed (#910), or there to use. */
enum class WidgetAvailability { Available, Greyed, Hidden }

/** One filter: its identity, how it binds to [Filters], its sizes and where it shows. */
data class SearchWidget(
  val id: SearchWidgetId,
  /** String keys. */
  val name: String,
  val shortName: String = name,
  val symbol: SearchSymbol,
  val kind: Kind,
  /** Its key in a scope's `fixed`. */
  val section: Section,
  /** The [Filters] properties it reads and clears, by name. The catalogue test checks every one is someone's. */
  val binds: Set<String>,
  /** In order of area; the resize handle steps through them in this order. */
  val sizes: List<WidgetSize>,
  val defaultSize: WidgetSize,
  /** Sizes with a view of the widget's own; every other size draws the generic content. */
  val customSizes: Set<WidgetSize> = emptySet(),
  val customPicker: Boolean = false,
  /** A list that grows with the library: its picker has a search field. */
  val searchable: Boolean = false,
  val optionsFrom: OptionsFrom = OptionsFrom.None,
  val introduced: Introduced = Introduced.Shown,
  /** TalkBack adjusts it (stars, segments). */
  val adjustable: Boolean = false,
  /** Its options are people: typing shows their faces. */
  val faces: Boolean = false,
  private val active: (Filters) -> Boolean,
  private val activeIn: (SearchScope) -> Boolean = { false },
  private val clearing: (Filters) -> Filters,
  private val tokening: (Filters) -> List<FieldToken>,
  private val removing: ((FieldToken, Filters) -> Filters)? = null,
  private val listing: (Options) -> List<WidgetOption>? = { emptyList() },
  private val choosing: (Filters) -> Set<String> = { emptySet() },
  private val selecting: (WidgetOption, Filters) -> Filters = { _, f -> f },
  private val without: (Options) -> Int? = { null },
  private val activeSymbol: (Filters) -> SearchSymbol? = { null },
  /** Null: the answer lacks this widget's dimension, which hides it (fail closed). */
  private val has: (SearchAvailability, wholeScope: Boolean) -> Boolean?,
  private val supporting: (SearchScope) -> Boolean = { true },
  private val needs: (SearchCapabilities) -> Boolean = { true },
  /** Its own way of reading what is typed (When's dates); null matches its options' names (`suggest`, TypingSuggest.kt). */
  internal val typing: ((String, Options, TypingWords) -> List<TypedOption>)? = null,
) {
  enum class Kind { Toggle, Single, Multi, Text, Range }

  /** Where a list widget's options come from: the server's lists grow with the library, a fixed enumeration does not. */
  enum class OptionsFrom { None, Fixed, Server }

  /** Where a widget this app has not seen in `searchLayout` goes. */
  enum class Introduced { Shown, Hidden }

  fun isCustom(size: WidgetSize) = size in customSizes

  // ---- Binding to the filters

  fun isActive(filters: Filters): Boolean = active(filters)

  /** Active because of the page too: a person page's own person. */
  fun isActive(filters: Filters, scope: SearchScope): Boolean = active(filters) || activeIn(scope)

  fun clear(filters: Filters): Filters = clearing(filters)

  fun tokens(filters: Filters): List<FieldToken> = tokening(filters)

  /** One token's value; a widget with one value clears. */
  fun remove(token: FieldToken, filters: Filters): Filters = removing?.invoke(token, filters) ?: clearing(filters)

  /** Null while its server list is on its way. A toggle has its one option; Text has none. */
  fun options(options: Options): List<WidgetOption>? = listing(options)

  fun selected(filters: Filters): Set<String> = choosing(filters)

  /** Chooses it, or takes it back if it was chosen: a multi adds or removes it, a single replaces its value, a toggle flips. */
  fun select(option: WidgetOption, filters: Filters): Filters = selecting(option, filters)

  /** A toggle's tap: on, or off again. Anything else is left as it is. */
  fun flip(filters: Filters): Filters {
    if (kind != Kind.Toggle) return filters
    val option = listing(Options())?.firstOrNull() ?: return filters
    return selecting(option, filters)
  }

  /**
   * How many photos there would be without this filter, from what is loaded: null where a list cannot tell (it leaves out photos with
   * no value, or counts a photo twice). "Nothing matches" then offers Clear filters.
   */
  fun countWithout(options: Options): Int? = without(options)

  /** The symbol it shows: its own, or its active one. */
  fun symbol(filters: Filters): SearchSymbol = if (active(filters)) activeSymbol(filters) ?: symbol else symbol

  /** The first chosen face, drawn in place of the symbol. */
  fun activeFace(filters: Filters): PersonFace? = tokening(filters).firstNotNullOfOrNull { it.face }

  fun accessibilityValue(filters: Filters): List<WidgetText> = tokening(filters).map { it.text }

  // ---- Where it shows

  fun fixedBy(scope: SearchScope) = section in scope.fixed

  fun supports(scope: SearchScope) = supporting(scope)

  fun requires(capabilities: SearchCapabilities) = needs(capabilities)

  /**
   * Hidden where the page fixes it or does not support it, where the server lacks it, or where the whole scope has none of it; greyed
   * where only the other filters leave none (#910). Server gates fail closed: an answer that lacks its dimension hides it. One that is
   * on always shows, so it can be changed or cleared. Unknown availability shows.
   */
  fun availability(
    filters: Filters,
    scope: SearchScope,
    capabilities: SearchCapabilities,
    wholeScope: SearchAvailability?,
    current: SearchAvailability?,
  ): WidgetAvailability {
    if (fixedBy(scope) || !supports(scope) || !requires(capabilities)) return WidgetAvailability.Hidden
    if (isActive(filters, scope)) return WidgetAvailability.Available
    if (wholeScope != null && has(wholeScope, true) != true) return WidgetAvailability.Hidden
    if (current != null) {
      val some = has(current, false) ?: return WidgetAvailability.Hidden
      if (!some) return WidgetAvailability.Greyed
    }
    return WidgetAvailability.Available
  }

  // ---- Sizes

  /**
   * The size a stored one is drawn at: itself where it is offered; otherwise the nearest offered size by the resize distance, the
   * default on a tie. A size this app does not know is drawn at the default.
   */
  fun drawnSize(stored: String): WidgetSize {
    val size = WidgetSize.of(stored) ?: return defaultSize
    if (size in sizes) return size
    val nearest = sizes.minOfOrNull { size.distance(it) } ?: 0.0
    val ties = sizes.filter { Math.abs(size.distance(it) - nearest) < 1e-9 }
    return if (defaultSize in ties) defaultSize else ties.firstOrNull() ?: defaultSize
  }

  /**
   * The size a handle drag asks for. The wanted size is [start] plus the finger's movement in cells, measured from where the touch
   * began; a finger half a cell right of where it began (or half its [room] to the screen's edge, if less) and at the grid's right edge
   * counts as every column. The nearest offered size wins, [current] favoured by [bias] of a cell; on a tie, the one the finger is
   * heading for, then the smaller stored area.
   */
  fun resized(
    start: WidgetSize,
    current: WidgetSize,
    moved: GridPoint,
    pitch: GridPoint,
    grid: Int,
    nearRightEdge: Boolean,
    bias: Double,
    room: Double = Double.POSITIVE_INFINITY,
  ): WidgetSize {
    val base = start.span(grid)
    var wantedColumns = base.first + moved.x / pitch.x
    var wantedRows = base.second + moved.y / pitch.y
    if (moved.x >= minOf(pitch.x, room) / 2 && nearRightEdge) wantedColumns = grid.toDouble()
    wantedColumns = wantedColumns.coerceIn(1.0, grid.toDouble())
    wantedRows = wantedRows.coerceIn(1.0, 4.0)
    val out = moved.x + moved.y > 0
    fun score(size: WidgetSize): Double {
      val (c, r) = size.span(grid)
      val d = Math.sqrt((c - wantedColumns) * (c - wantedColumns) + (r - wantedRows) * (r - wantedRows))
      return d - if (size == current) bias else 0.0
    }
    fun area(size: WidgetSize) = size.span(grid).let { it.first * it.second }
    return sizes.minWithOrNull { a, b ->
      val sa = score(a)
      val sb = score(b)
      when {
        Math.abs(sa - sb) > 1e-9 -> sa.compareTo(sb)
        area(a) != area(b) -> if (out) area(b).compareTo(area(a)) else area(a).compareTo(area(b))
        // Drawn the same on two columns: the smaller.
        else -> a.area.compareTo(b.area)
      }
    } ?: current
  }

  companion object {
    val all: List<SearchWidget> get() = SearchWidgetId.entries.map { it.descriptor }

    /** Every widget at its default size, in the catalogue's order. */
    val defaultLayout: List<WidgetEntry> get() = all.map { WidgetEntry(it.id, it.defaultSize) }

    /** The three the owner named; Tags is one edit away. */
    val defaultQuick: List<SearchWidgetId> = listOf(SearchWidgetId.People, SearchWidgetId.When, SearchWidgetId.Places)
  }
}

/** A widget and the size it stands at. */
data class WidgetEntry(val id: SearchWidgetId, val size: WidgetSize)

// ---- The search state, through the catalogue

/** A widget as one page shows it. A hidden one is not listed at all; [isEnabled] false is greyed. */
data class SearchWidgetState(
  val id: SearchWidgetId, val isActive: Boolean, val isEnabled: Boolean,
  /** Favorites as two choices, because a member shares theirs here. */
  val isDivided: Boolean = false,
) {
  /** The widget as this page shows it. */
  val descriptor: SearchWidget get() = if (isDivided) Catalogue.dividedFavorites else id.descriptor
}

/** Those of [ids] that show on this page, in that order. Stock Immich has no options, so no widget that lists the server's. */
fun SearchState.widgets(
  ids: List<SearchWidgetId> = SearchWidgetId.entries,
  scope: SearchScope,
  capabilities: SearchCapabilities,
  options: Options,
  wholeScope: SearchAvailability?,
): List<SearchWidgetState> {
  // Once chosen it stays, so that it can be changed back.
  val isShared = scope.offersSharedFavorites &&
    ((wholeScope ?: options.availability)?.hasSharedFavorites == true || filters.favorites == FavoritesFilter.Shared)
  return ids.mapNotNull { id ->
    val isDivided = id == SearchWidgetId.Favorites && isShared
    val widget = if (isDivided) Catalogue.dividedFavorites else id.descriptor
    if (!options.facetsSupported && widget.optionsFrom == SearchWidget.OptionsFrom.Server) return@mapNotNull null
    val shown = widget.availability(filters, scope, capabilities, wholeScope, options.availability)
    if (shown == WidgetAvailability.Hidden) null
    else SearchWidgetState(id, widget.isActive(filters, scope), shown == WidgetAvailability.Available, isDivided)
  }
}

/** Those that are on and that this page does not fix. */
fun SearchState.activeWidgets(scope: SearchScope): List<SearchWidgetId> =
  SearchWidget.all.filter { it.isActive(filters) && !it.fixedBy(scope) }.map { it.id }

/** One per value, in the catalogue's order; never the page's own. */
fun SearchState.tokens(scope: SearchScope): List<FieldToken> = activeWidgets(scope).flatMap { it.descriptor.tokens(filters) }

fun SearchState.clear(widget: SearchWidgetId): SearchState = copy(filters = widget.descriptor.clear(filters))

fun SearchState.remove(token: FieldToken): SearchState = copy(filters = token.widget.descriptor.remove(token, filters))

/** How many filters are on, the query included. Clear all shows from two. A page's own person does not count. */
fun SearchState.activeFilterCount(scope: SearchScope): Int = activeWidgets(scope).size + if (isQueryMode) 1 else 0

fun SearchState.offersClearAll(scope: SearchScope): Boolean = activeFilterCount(scope) >= 2

/** A filter to drop where nothing matches, and how many photos there would be without it. */
data class SearchWithout(val widget: SearchWidgetId, val count: Int) {
  companion object {
    /** The two that bring most back; the catalogue's order breaks a tie. */
    fun best(offered: List<SearchWithout>): List<SearchWithout> =
      offered.withIndex().sortedWith(compareByDescending<IndexedValue<SearchWithout>> { it.value.count }.thenBy { it.index }).map { it.value }.take(2)
  }
}

/** Up to two filters to drop, those that bring most back. None where no widget can tell: "Clear filters" is offered instead. */
fun SearchState.withouts(scope: SearchScope, options: Options): List<SearchWithout> = SearchWithout.best(
  activeWidgets(scope).mapNotNull { id -> id.descriptor.countWithout(options)?.takeIf { it > 0 }?.let { SearchWithout(id, it) } },
)

// ---- The catalogue

/** Ids of a place or a camera: the country or make, then the city or model. */
private const val PART = "\u001F"

private fun joined(a: String, b: String?) = if (b == null) a else a + PART + b

private fun split(id: String): Pair<String, String?> = id.split(PART).let { it[0] to it.getOrNull(1) }

/** A toggle's one option. */
private const val ON = "on"

/** Favorites' second one, where members share theirs. */
private const val SHARED = "shared"

private fun nonBlank(text: String?): String? = text?.trim()?.takeIf { it.isNotEmpty() }

private fun PersonPick.face(): PersonFace? = profileId?.let { PersonFace(it, profileType, profileSpaceId) }

private fun PlacePick.label(): String = city ?: state ?: country ?: ""

private fun mediaKey(media: MediaFilter) = if (media == MediaFilter.Videos) "filter_sheet_media_videos" else "filter_sheet_media_photos"

private fun albumKey(album: AlbumFilter) = if (album == AlbumFilter.NotInAlbum) "filter_has_no_album" else "filter_has_album"

private val MediaFilter.wire: String? get() = when (this) {
  MediaFilter.All -> null
  MediaFilter.Photos -> "image"
  MediaFilter.Videos -> "video"
}

private val AlbumFilter.wire: String? get() = when (this) {
  AlbumFilter.Any -> null
  AlbumFilter.InAlbum -> "inAlbum"
  AlbumFilter.NotInAlbum -> "notInAlbum"
}

/** The years of the months, newest first, each with the photos of its months. */
internal fun yearsOf(months: List<MonthCount>): List<Pair<Int, Int>> =
  months.groupBy { it.year }.map { (year, of) -> year to of.sumOf { it.count } }.sortedByDescending { it.first }

private fun toggled(date: DateFilter, current: DateFilter?): DateFilter? = if (current == date) null else date

private object Catalogue {
  val people = SearchWidget(
    SearchWidgetId.People, name = "people", symbol = SearchSymbol.Person, kind = SearchWidget.Kind.Multi, section = Section.People,
    binds = setOf("people"), sizes = listOf(WidgetSize.Tile, WidgetSize.Small, WidgetSize.Medium, WidgetSize.Large), defaultSize = WidgetSize.Small,
    customSizes = setOf(WidgetSize.Small, WidgetSize.Medium, WidgetSize.Large), customPicker = true, searchable = true,
    optionsFrom = SearchWidget.OptionsFrom.Server, faces = true,
    active = { it.people.isNotEmpty() }, activeIn = { it.fixedPerson() != null }, clearing = { it.copy(people = emptyList()) },
    tokening = { f -> f.people.map { FieldToken(SearchWidgetId.People, it.filterId, WidgetText.Verbatim(it.name), it.face()) } },
    removing = { token, f -> f.copy(people = f.people.filter { it.filterId != token.id }) },
    listing = { o ->
      o.people?.map {
        WidgetOption(
          it.filterId, WidgetText.Verbatim(it.name), it.count, it.profileId?.let { id -> PersonFace(id, it.profileType, it.profileSpaceId) },
          SearchSymbol.Pets.takeIf { _ -> it.isPet == true },
        )
      }
    },
    choosing = { f -> f.people.map { it.filterId }.toSet() },
    selecting = { option, f ->
      val face = option.face
      SearchState(filters = f).togglePerson(PersonPick(option.id, option.name, face?.id, face?.type, face?.spaceId)).filters
    },
    has = { a, _ -> a.hasPeople },
  )

  val whenWidget = SearchWidget(
    SearchWidgetId.When, name = "when", symbol = SearchSymbol.CalendarToday, kind = SearchWidget.Kind.Range, section = Section.When,
    binds = setOf("date"), sizes = listOf(WidgetSize.Tile, WidgetSize.Small, WidgetSize.Medium, WidgetSize.Large), defaultSize = WidgetSize.Small,
    customSizes = setOf(WidgetSize.Small, WidgetSize.Medium, WidgetSize.Large), customPicker = true, optionsFrom = SearchWidget.OptionsFrom.Server,
    active = { it.date != null }, clearing = { it.copy(date = null) },
    tokening = { f -> listOfNotNull(f.date?.let { FieldToken(SearchWidgetId.When, "date", WidgetText.Date(it)) }) },
    listing = { o -> o.months?.let { months -> yearsOf(months).map { (year, count) -> WidgetOption("$year", WidgetText.Date(DateFilter.Year(year)), count) } } },
    choosing = { f ->
      when (val date = f.date) {
        is DateFilter.Year -> setOf("${date.year}")
        is DateFilter.Month -> setOf("${date.year}-${date.month}")
        is DateFilter.Decade -> setOf("${date.start}s")
        else -> emptySet()
      }
    },
    selecting = { option, f ->
      val decade = option.id.takeIf { it.endsWith("s") }?.dropLast(1)?.toIntOrNull()
      if (decade != null) {
        f.copy(date = toggled(DateFilter.Decade(decade), f.date))
      } else {
        val parts = option.id.split("-").mapNotNull { it.toIntOrNull() }
        val year = parts.firstOrNull()
        if (year == null) f else f.copy(date = toggled(if (parts.size > 1) DateFilter.Month(year, parts[1]) else DateFilter.Year(year), f.date))
      }
    },
    // Every photo has a month, and the months leave out When's own filter.
    without = { o -> o.months?.sumOf { it.count } },
    has = { a, _ -> a.hasAssets },
    typing = { text, o, words -> typedDates(text, o.months.orEmpty(), words.monthNames) },
  )

  val places = SearchWidget(
    SearchWidgetId.Places, name = "places", symbol = SearchSymbol.LocationOn, kind = SearchWidget.Kind.Single, section = Section.Places,
    binds = setOf("place"), sizes = listOf(WidgetSize.Tile, WidgetSize.Small, WidgetSize.Medium, WidgetSize.Large), defaultSize = WidgetSize.Medium,
    customSizes = setOf(WidgetSize.Small, WidgetSize.Medium, WidgetSize.Large), customPicker = true, searchable = true,
    optionsFrom = SearchWidget.OptionsFrom.Server,
    active = { it.place != null }, clearing = { it.copy(place = null) },
    tokening = { f -> listOfNotNull(f.place?.let { FieldToken(SearchWidgetId.Places, "place", WidgetText.Verbatim(it.label())) }) },
    listing = { o ->
      o.countries?.flatMap { country ->
        listOf(WidgetOption(country.country, WidgetText.Verbatim(country.country), country.count)) +
          country.cities.orEmpty().map { WidgetOption(joined(country.country, it.city), WidgetText.Verbatim(it.city), it.count, parent = country.country) }
      }
    },
    choosing = { f -> f.place?.country?.let { setOf(joined(it, f.place.city)) }.orEmpty() },
    selecting = { option, f ->
      val (country, city) = split(option.id)
      val tapped = PlacePick(country = country, city = city)
      f.copy(place = if (f.place?.country == country && f.place.city == city) null else tapped)
    },
    has = { a, _ -> a.hasPlaces },
  )

  val favorites = favorites(shared = false)

  /** Favorites where a member shares theirs with the viewer: two choices in place of the switch. */
  val dividedFavorites = favorites(shared = true)

  private fun favorites(shared: Boolean): SearchWidget {
    fun options(mine: String, others: String) =
      listOfNotNull(WidgetOption(ON, WidgetText.Key(mine)), WidgetOption(SHARED, WidgetText.Key(others)).takeIf { shared })
    return SearchWidget(
      SearchWidgetId.Favorites, name = "favorites", symbol = SearchSymbol.Favorite,
      kind = if (shared) SearchWidget.Kind.Single else SearchWidget.Kind.Toggle, section = Section.Favorites, binds = setOf("favoritesOnly", "sharedFavorites"),
      sizes = listOf(WidgetSize.Tile, WidgetSize.Strip), defaultSize = WidgetSize.Tile,
      optionsFrom = if (shared) SearchWidget.OptionsFrom.Fixed else SearchWidget.OptionsFrom.None,
      active = { it.favoritesOnly }, clearing = { it.favorites(FavoritesFilter.All) },
      tokening = { f ->
        when (f.favorites) {
          FavoritesFilter.All -> emptyList()
          FavoritesFilter.Mine -> listOf(FieldToken(SearchWidgetId.Favorites, ON, WidgetText.Key("favorites")))
          FavoritesFilter.Shared -> listOf(FieldToken(SearchWidgetId.Favorites, SHARED, WidgetText.Key("filter_shared_favorites")))
        }
      },
      // Under the widget's own name, so short; typing says them whole.
      listing = { if (shared) options("search_mode_favorites_mine", "search_mode_favorites_shared") else options("favorites", "") },
      choosing = { f ->
        when (f.favorites) {
          FavoritesFilter.All -> emptySet()
          FavoritesFilter.Mine -> setOf(ON)
          FavoritesFilter.Shared -> setOf(SHARED)
        }
      },
      selecting = { option, f ->
        val choice = if (option.id == SHARED) FavoritesFilter.Shared else FavoritesFilter.Mine
        f.favorites(if (f.favorites == choice) FavoritesFilter.All else choice)
      },
      activeSymbol = { SearchSymbol.FavoriteFilled },
      // Somebody else's are reason enough to show it.
      has = { a, _ -> a.hasFavorites || shared && a.hasSharedFavorites },
      typing = { text, _, words ->
        if (!Fuzzy.has(text, 3)) emptyList()
        else options("favorites", "filter_shared_favorites").mapNotNull { option ->
          val name = words.name(option.label)
          Fuzzy.score(name, text)?.let { TypedOption(option, name, it) }
        }
      },
    )
  }

  val mediaType = SearchWidget(
    SearchWidgetId.MediaType, name = "search_mode_photo_or_video", shortName = "media_type", symbol = SearchSymbol.Image,
    kind = SearchWidget.Kind.Single, section = Section.MediaType, binds = setOf("media"),
    sizes = listOf(WidgetSize.Tile, WidgetSize.Strip, WidgetSize.Row), defaultSize = WidgetSize.Strip, optionsFrom = SearchWidget.OptionsFrom.Fixed,
    adjustable = true,
    active = { it.media != MediaFilter.All }, clearing = { it.copy(media = MediaFilter.All) },
    tokening = { f -> if (f.media == MediaFilter.All) emptyList() else listOf(FieldToken(SearchWidgetId.MediaType, "type", WidgetText.Key(mediaKey(f.media)))) },
    listing = { o ->
      listOf(MediaFilter.Photos to SearchKind.Image, MediaFilter.Videos to SearchKind.Video).map { (media, kind) ->
        WidgetOption(
          media.wire!!, WidgetText.Key(mediaKey(media)), o.mediaTypes?.firstOrNull { it.type == kind }?.count,
          symbol = if (media == MediaFilter.Videos) SearchSymbol.Videocam else SearchSymbol.Image,
        )
      }
    },
    choosing = { f -> setOfNotNull(f.media.wire) },
    selecting = { option, f ->
      val media = MediaFilter.entries.firstOrNull { it.wire == option.id }
      if (media == null) f else f.copy(media = if (f.media == media) MediaFilter.All else media)
    },
    // Every photo is one or the other, and the list leaves out its own filter.
    without = { o -> o.mediaTypes?.let { types -> if (types.any { it.count == null }) null else types.sumOf { it.count ?: 0 } } },
    activeSymbol = { f -> if (f.media == MediaFilter.Videos) SearchSymbol.Videocam else SearchSymbol.Image },
    has = { a, whole -> if (whole) a.hasImages && a.hasVideos else a.hasImages || a.hasVideos },
  )

  val archived = toggle(
    SearchWidgetId.Archived, "archived", SearchSymbol.Archive, null, Section.Archived, "archivedOnly",
    isOn = { it.archivedOnly }, set = { f, on -> f.archivedOnly(on) }, has = { _, _ -> true },
  )

  val rating = SearchWidget(
    SearchWidgetId.Rating, name = "rating", shortName = "filter_sheet_deep_rating_section", symbol = SearchSymbol.Star,
    kind = SearchWidget.Kind.Single, section = Section.Rating, binds = setOf("minRating"),
    sizes = listOf(WidgetSize.Tile, WidgetSize.Strip, WidgetSize.Row), defaultSize = WidgetSize.Row, customSizes = setOf(WidgetSize.Row),
    optionsFrom = SearchWidget.OptionsFrom.Fixed, adjustable = true,
    active = { it.minRating != null }, clearing = { it.copy(minRating = null) },
    tokening = { f -> listOfNotNull(f.minRating?.let { FieldToken(SearchWidgetId.Rating, "rating", WidgetText.Stars(it)) }) },
    // All five always show, whatever the counts.
    listing = { o -> (1..5).map { stars -> WidgetOption("$stars", WidgetText.Stars(stars), o.ratings?.firstOrNull { it.rating == stars }?.count) } },
    choosing = { f -> setOfNotNull(f.minRating?.toString()) },
    selecting = { option, f -> option.id.toIntOrNull()?.let { stars -> f.copy(minRating = if (f.minRating == stars) null else stars) } ?: f },
    activeSymbol = { SearchSymbol.StarFilled },
    has = { a, _ -> a.hasRatings },
  )

  val tags = SearchWidget(
    SearchWidgetId.Tags, name = "tags", symbol = SearchSymbol.Sell, kind = SearchWidget.Kind.Multi, section = Section.Tags, binds = setOf("tags"),
    sizes = listOf(WidgetSize.Tile, WidgetSize.Strip, WidgetSize.Small, WidgetSize.Medium), defaultSize = WidgetSize.Strip, customPicker = true,
    searchable = true, optionsFrom = SearchWidget.OptionsFrom.Server,
    active = { it.tags.isNotEmpty() }, clearing = { it.copy(tags = emptyList()) },
    tokening = { f -> f.tags.map { FieldToken(SearchWidgetId.Tags, it.id, WidgetText.Verbatim("#${it.value}")) } },
    removing = { token, f -> f.copy(tags = f.tags.filter { it.id != token.id }) },
    listing = { o -> o.tags?.map { WidgetOption(it.id, WidgetText.Verbatim(it.value), it.count) } },
    choosing = { f -> f.tags.map { it.id }.toSet() },
    selecting = { option, f -> SearchState(filters = f).toggleTag(TagPick(option.id, option.name)).filters },
    has = { a, _ -> a.hasTags },
  )

  val camera = SearchWidget(
    SearchWidgetId.Camera, name = "camera", symbol = SearchSymbol.PhotoCamera, kind = SearchWidget.Kind.Single, section = Section.Camera,
    binds = setOf("camera"), sizes = listOf(WidgetSize.Tile, WidgetSize.Strip, WidgetSize.Small), defaultSize = WidgetSize.Strip, searchable = true,
    optionsFrom = SearchWidget.OptionsFrom.Server,
    active = { it.camera != null }, clearing = { it.copy(camera = null) },
    tokening = { f -> listOfNotNull(f.camera?.let { FieldToken(SearchWidgetId.Camera, "camera", WidgetText.Verbatim(it.model ?: it.make)) }) },
    listing = { o ->
      o.cameras?.flatMap { make ->
        listOf(WidgetOption(make.make, WidgetText.Verbatim(make.make), make.count)) +
          make.models.orEmpty().map { WidgetOption(joined(make.make, it.model), WidgetText.Verbatim(it.model), it.count, parent = make.make) }
      }
    },
    choosing = { f -> setOfNotNull(f.camera?.let { joined(it.make, it.model) }) },
    selecting = { option, f ->
      val (make, model) = split(option.id)
      val tapped = CameraPick(make, model)
      f.copy(camera = if (f.camera == tapped) null else tapped)
    },
    has = { a, _ -> a.hasCameras },
  )

  val text = SearchWidget(
    SearchWidgetId.Text, name = "filter_text", symbol = SearchSymbol.DocumentScanner, kind = SearchWidget.Kind.Text, section = Section.Text,
    binds = setOf("text"), sizes = listOf(WidgetSize.Tile, WidgetSize.Strip, WidgetSize.Row), defaultSize = WidgetSize.Row,
    customSizes = setOf(WidgetSize.Row), customPicker = true, searchable = true,
    active = { !it.text.isEmpty }, clearing = { it.copy(text = TextFilters()) },
    tokening = { f ->
      listOf("ocr" to f.text.ocr, "fileName" to f.text.fileName, "description" to f.text.description).mapNotNull { (id, text) ->
        nonBlank(text)?.let { FieldToken(SearchWidgetId.Text, id, WidgetText.Verbatim("“$it”")) }
      }
    },
    removing = { token, f ->
      when (token.id) {
        "ocr" -> f.copy(text = f.text.copy(ocr = null))
        "fileName" -> f.copy(text = f.text.copy(fileName = null))
        "description" -> f.copy(text = f.text.copy(description = null))
        else -> f.copy(text = TextFilters())
      }
    },
    has = { _, _ -> true },
  )

  val albums = SearchWidget(
    SearchWidgetId.Albums, name = "albums", symbol = SearchSymbol.PhotoAlbum, kind = SearchWidget.Kind.Single, section = Section.Albums,
    binds = setOf("album"), sizes = listOf(WidgetSize.Tile, WidgetSize.Strip), defaultSize = WidgetSize.Tile, optionsFrom = SearchWidget.OptionsFrom.Fixed,
    active = { it.album != AlbumFilter.Any }, clearing = { it.copy(album = AlbumFilter.Any) },
    tokening = { f -> if (f.album == AlbumFilter.Any) emptyList() else listOf(FieldToken(SearchWidgetId.Albums, "album", WidgetText.Key(albumKey(f.album)))) },
    listing = { listOf(AlbumFilter.InAlbum, AlbumFilter.NotInAlbum).map { WidgetOption(it.wire!!, WidgetText.Key(albumKey(it))) } },
    choosing = { f -> setOfNotNull(f.album.wire) },
    selecting = { option, f ->
      val album = AlbumFilter.entries.firstOrNull { it.wire == option.id }
      if (album == null) f else f.copy(album = if (f.album == album) AlbumFilter.Any else album)
    },
    has = { a, _ -> a.hasAssetsInAlbum && a.hasAssetsNotInAlbum },
    // Stock Immich drops "in an album" in silence: a filter that narrows nothing is worse than none, so it is not offered there.
    needs = { it.isGallery },
  )

  /** Untagged goes only with the scope's last tag: under filters, it stays a choice while anything is left. */
  val untagged = toggle(
    SearchWidgetId.Untagged, "untagged", SearchSymbol.LabelOff, null, Section.Untagged, "untagged",
    isOn = { it.untagged }, set = { f, on -> SearchState(filters = f).untagged(on).filters }, has = { a, whole -> !whole || a.hasTags },
  )

  /**
   * Photos with a face the viewer has no name for: whose faces and names count is the server's to say. As wide as the
   * page, or a tile: beside the switch of a strip its name is cut short.
   */
  val unidentifiedPeople = toggle(
    SearchWidgetId.UnidentifiedPeople, "filter_unidentified_people", SearchSymbol.PersonQuestion, null, Section.UnidentifiedPeople, "unidentifiedPeople",
    sizes = listOf(WidgetSize.Tile, WidgetSize.Row), defaultSize = WidgetSize.Row,
    isOn = { it.unidentifiedPeople }, set = { f, on -> f.copy(unidentifiedPeople = on) }, needs = { it.unidentifiedPeople }, has = { a, _ -> a.hasUnidentifiedPeople },
  )

  /** Toggles are alike: one option, a tile or a strip, their name as their token. */
  private fun toggle(
    id: SearchWidgetId,
    name: String,
    symbol: SearchSymbol,
    activeSymbol: SearchSymbol?,
    section: Section,
    binds: String,
    sizes: List<WidgetSize> = listOf(WidgetSize.Tile, WidgetSize.Strip),
    defaultSize: WidgetSize = WidgetSize.Tile,
    isOn: (Filters) -> Boolean,
    set: (Filters, Boolean) -> Filters,
    needs: (SearchCapabilities) -> Boolean = { true },
    has: (SearchAvailability, Boolean) -> Boolean?,
  ) = SearchWidget(
    id, name = name, symbol = symbol, kind = SearchWidget.Kind.Toggle, section = section, binds = setOf(binds),
    sizes = sizes, defaultSize = defaultSize,
    active = isOn, clearing = { set(it, false) },
    tokening = { f -> if (isOn(f)) listOf(FieldToken(id, ON, WidgetText.Key(name))) else emptyList() },
    listing = { listOf(WidgetOption(ON, WidgetText.Key(name))) },
    choosing = { f -> if (isOn(f)) setOf(ON) else emptySet() },
    selecting = { _, f -> set(f, !isOn(f)) },
    activeSymbol = { activeSymbol },
    needs = needs,
    has = has,
  )
}
