package de.opennoodle.gallery.core.rest.search

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier
import java.time.LocalDate

/** The widget catalogue (iOS `SearchWidgetsTests`): the catalogue can't ship a widget that breaks the rules everything else relies on. */
class SearchWidgetsTest {
  companion object {
    val everything = SearchAvailability(true, true, true, true, true, true, true, true, true, true, true, hasUnidentifiedPeople = true)

    fun availability(change: (SearchAvailability) -> SearchAvailability) = change(everything)

    /** Every stored property set in one of them: tags and untagged exclude each other. */
    val samples: List<Filters> = listOf(
      SearchState().togglePerson(PersonPick("person:a", "Anna", "a", "user-person")).togglePerson(PersonPick("person:b", "Ben"))
        .toggleTag(TagPick("t1", "beach")).toggleTag(TagPick("t2", "food")).place(PlacePick("Japan", city = "Kyoto"))
        .camera(CameraPick("Sony", "A7")).minRating(3).media(MediaFilter.Videos).favoritesOnly(true).album(AlbumFilter.NotInAlbum)
        .archivedOnly(true).text(TextFilters(ocr = "menu", fileName = "IMG", description = "dinner")).unidentifiedPeople(true).date(DateFilter.Year(2024)).filters,
      SearchState().untagged(true).media(MediaFilter.Photos).album(AlbumFilter.InAlbum).favorites(FavoritesFilter.Shared)
        .date(DateFilter.Custom(from = LocalDate.of(2026, 12, 6).toEpochDay())).filters,
    )

    /** Every list loaded, with counts. */
    val loaded = Options(
      availability = everything,
      total = 9,
      months = listOf(MonthCount(2024, 6, 4), MonthCount(2023, 1, 5)),
      people = listOf(
        PersonOption("person:a", "Anna", 4, profileId = "a", profileType = "user-person"),
        PersonOption("person:r", "Rex", 2, isPet = true),
      ),
      tags = listOf(TagOption("t1", "beach", 3)),
      countries = listOf(CountryOption("Japan", 5, listOf(CityOption("Kyoto", 3)))),
      cameras = listOf(CameraMakeOption("Sony", 2, listOf(CameraModelOption("A7", 2)))),
      ratings = listOf(RatingOption(5, 1), RatingOption(3, 2)),
      mediaTypes = listOf(MediaTypeOption(SearchKind.Image, 6), MediaTypeOption(SearchKind.Video, 3)),
    )

    val gallery = SearchCapabilities(isGallery = true, searchOptions = true, localTakenRange = true, features = setOf(SearchCapabilities.UNIDENTIFIED_PEOPLE))

    private val fields = Filters::class.java.declaredFields.filter { !Modifier.isStatic(it.modifiers) }.onEach { it.isAccessible = true }

    fun children(filters: Filters): Map<String, Any?> = fields.associate { it.name to it.get(filters) }
  }

  @Test
  fun `ids are unique and stable, and each descriptor is its own`() {
    val stored = listOf("people", "when", "places", "favorites", "mediaType", "archived", "rating", "tags", "camera", "text", "albums", "untagged", "unidentifiedPeople")
    assertEquals(stored, SearchWidgetId.entries.map { it.wire })
    for (id in SearchWidgetId.entries) assertEquals(id, id.descriptor.id)
    assertEquals(SearchWidgetId.entries, SearchWidgetId.entries.map { SearchWidgetId.of(it.wire) })
    assertNull(SearchWidgetId.of("lens"))
  }

  @Test
  fun `sizes are offered by area and hold the default`() {
    for (widget in SearchWidget.all) {
      assertTrue("${widget.id}", widget.defaultSize in widget.sizes)
      assertEquals("${widget.id}", widget.sizes.distinct(), widget.sizes)
      assertTrue("${widget.id}", widget.sizes.zipWithNext().all { (a, b) -> a.area <= b.area })
      assertTrue("${widget.id}", widget.sizes.containsAll(widget.customSizes))
    }
  }

  @Test
  fun `every string key is in English`() {
    val repo = File(System.getProperty("gallery.fixtures.dir")).absoluteFile.parentFile.parentFile
    val english = listOf("i18n/en.json", "i18n/gallery/en.json").flatMap { Json.parseToJsonElement(File(repo, it).readText()).jsonObject.keys }.toSet()
    for (widget in SearchWidget.all) {
      val texts = samples.flatMap(widget::tokens).map { it.text } + widget.options(loaded).orEmpty().map { it.label }
      val keys = listOf(widget.name, widget.shortName) + texts.filterIsInstance<WidgetText.Key>().map { it.key }
      for (key in keys) assertTrue("${widget.id}: $key", key in english)
    }
  }

  @Test
  fun `every symbol is from the list search draws`() {
    assertEquals(
      listOf(
        "Person", "PersonQuestion", "Pets", "CalendarToday", "LocationOn", "Sell", "LabelOff", "PhotoCamera", "Star", "StarFilled", "Favorite", "FavoriteFilled",
        "Archive", "Image", "Videocam", "PhotoAlbum", "Spaces", "DocumentScanner",
      ),
      SearchSymbol.entries.map { it.name },
    )
    assertEquals(
      listOf(SearchSymbol.Person, SearchSymbol.CalendarToday, SearchSymbol.LocationOn, SearchSymbol.Favorite, SearchSymbol.Image, SearchSymbol.Archive,
        SearchSymbol.Star, SearchSymbol.Sell, SearchSymbol.PhotoCamera, SearchSymbol.DocumentScanner, SearchSymbol.PhotoAlbum, SearchSymbol.LabelOff, SearchSymbol.PersonQuestion),
      SearchWidget.all.map { it.symbol },
    )
  }

  @Test
  fun `clearing makes it inactive`() {
    for (widget in SearchWidget.all) {
      assertTrue("${widget.id} is on in some sample", samples.any(widget::isActive))
      assertFalse("${widget.id}", widget.isActive(Filters()))
      for (filters in samples.filter(widget::isActive)) assertFalse("${widget.id}", widget.isActive(widget.clear(filters)))
    }
  }

  @Test
  fun `lists that grow with the library are searchable`() {
    for (widget in SearchWidget.all) {
      when {
        widget.kind == SearchWidget.Kind.Multi || (widget.kind == SearchWidget.Kind.Single && widget.optionsFrom == SearchWidget.OptionsFrom.Server) ->
          assertTrue("${widget.id}", widget.searchable)
        widget.kind == SearchWidget.Kind.Toggle || widget.optionsFrom == SearchWidget.OptionsFrom.Fixed -> assertFalse("${widget.id}", widget.searchable)
      }
    }
  }

  /** A filter no widget binds could never be shown, cleared or counted. */
  @Test
  fun `every Filters property is some widget's, and what a widget binds is what clearing it changes`() {
    val empty = children(Filters())
    val labels = empty.keys
    assertEquals(
      setOf("people", "tags", "untagged", "place", "camera", "minRating", "media", "favoritesOnly", "sharedFavorites", "album", "archivedOnly", "text", "date", "unidentifiedPeople"),
      labels,
    )
    // The samples set every property, so a new one fails here until it is added to them.
    for (label in labels) assertTrue("no sample sets $label", samples.any { children(it)[label] != empty[label] })
    val bound = SearchWidget.all.flatMap { it.binds }.toSet()
    assertEquals("bound by no widget", emptySet<String>(), labels - bound)
    assertEquals("not a filter", emptySet<String>(), bound - labels)
    for (widget in SearchWidget.all) {
      val changed = samples.flatMap { sample ->
        val before = children(sample)
        val after = children(widget.clear(sample))
        labels.filter { before[it] != after[it] }
      }.toSet()
      assertEquals("${widget.id}", widget.binds, changed)
    }
  }

  @Test
  fun `choosing an option and choosing it again`() {
    for (widget in SearchWidget.all) {
      for (option in widget.options(loaded).orEmpty()) {
        val on = widget.select(option, Filters())
        assertTrue("${widget.id} ${option.id}", widget.selected(on) == setOf(option.id) && widget.isActive(on))
        val off = widget.select(option, on)
        assertTrue("${widget.id} ${option.id}", widget.selected(off).isEmpty() && !widget.isActive(off))
      }
    }
    // A multi keeps the others; a single replaces its value.
    val people = SearchWidgetId.People.descriptor
    val places = SearchWidgetId.Places.descriptor
    var filters = people.options(loaded)!!.fold(Filters()) { f, o -> people.select(o, f) }
    assertEquals(setOf("person:a", "person:r"), people.selected(filters))
    assertEquals("a", filters.people.first().profileId)
    filters = places.options(loaded)!!.fold(filters) { f, o -> places.select(o, f) }
    assertEquals(PlacePick("Japan", city = "Kyoto"), filters.place)
    // Choosing a tag turns untagged off, and the reverse.
    val untagged = SearchWidgetId.Untagged.descriptor
    val tags = SearchWidgetId.Tags.descriptor
    filters = tags.select(tags.options(loaded)!![0], untagged.select(WidgetOption("on", WidgetText.Key("untagged")), filters))
    assertTrue(!untagged.isActive(filters) && tags.isActive(filters))
    assertTrue(untagged.isActive(untagged.flip(filters)) && !tags.isActive(untagged.flip(filters)))
  }

  /** Where a member shares theirs, favorites are a choice of two: one's own, or also those. */
  @Test
  fun `favorites divide in two where a member shares theirs`() {
    val state = SearchState().widgets(listOf(SearchWidgetId.Favorites), SearchScope.Photos(), gallery, Options(availability = availability { it.copy(hasSharedFavorites = true) }), null)
    val widget = state.single().descriptor
    val (mine, shared) = widget.options(loaded)!!
    assertEquals(listOf(WidgetText.Key("search_mode_favorites_mine"), WidgetText.Key("search_mode_favorites_shared")), listOf(mine.label, shared.label))
    assertEquals(SearchWidget.Kind.Single, widget.kind)
    var f = widget.select(mine, Filters())
    assertEquals(FavoritesFilter.Mine to setOf(mine.id), f.favorites to widget.selected(f))
    f = widget.select(shared, f)
    assertEquals("one in place of the other", FavoritesFilter.Shared to setOf(shared.id), f.favorites to widget.selected(f))
    assertEquals(listOf(WidgetText.Key("filter_shared_favorites")), widget.tokens(f).map { it.text })
    assertEquals("chosen again it is taken back", FavoritesFilter.All, widget.select(shared, f).favorites)
    // Everything else about it is the switch's.
    val plain = SearchWidgetId.Favorites.descriptor
    assertEquals(SearchWidget.Kind.Toggle to 1, plain.kind to plain.options(loaded)!!.size)
    assertEquals(listOf(plain.id, plain.name, plain.sizes, plain.defaultSize), listOf(widget.id, widget.name, widget.sizes, widget.defaultSize))
    assertEquals(plain.tokens(f), widget.tokens(f))
    assertEquals(Filters(), plain.clear(f))
  }

  /**
   * Divided in Photos and in a space only, and only while the server says a member shares theirs: one that does not say (an older
   * server) has the switch alone. Chosen, it stays whatever the server says, so that it can be changed back.
   */
  @Test
  fun `where favorites are divided`() {
    fun shown(scope: SearchScope, whole: Boolean? = null, now: Boolean? = null, mine: Boolean = true, favorites: FavoritesFilter = FavoritesFilter.All): SearchWidgetState? {
      fun of(shared: Boolean?) = shared?.let { s -> availability { it.copy(hasFavorites = mine, hasSharedFavorites = s) } }
      return SearchState().favorites(favorites).widgets(listOf(SearchWidgetId.Favorites), scope, gallery, Options(availability = of(now)), of(whole)).firstOrNull()
    }
    for (scope in listOf(SearchScope.Photos(), SearchScope.Space("s"))) {
      assertEquals("$scope", true, shown(scope, whole = true, now = true)?.isDivided)
      assertEquals("the whole scope not read yet: $scope", true, shown(scope, now = true)?.isDivided)
      assertEquals("other filters leave none of them: $scope", true, shown(scope, whole = true, now = false)?.isDivided)
      assertEquals("$scope", false, shown(scope, whole = false, now = false)?.isDivided)
      assertEquals("nothing read: $scope", false, shown(scope)?.isDivided)
      assertEquals("chosen: $scope", true, shown(scope, whole = false, now = false, favorites = FavoritesFilter.Shared)?.isDivided)
      // Somebody else's alone are reason enough to show it, and not to grey it.
      assertEquals("$scope", true, shown(scope, whole = true, now = true, mine = false)?.isEnabled)
      assertEquals("$scope", false, shown(scope, whole = true, now = false, mine = false)?.isEnabled)
      assertNull("$scope", shown(scope, whole = false, now = false, mine = false))
    }
    assertEquals(false, shown(SearchScope.Album("a"), whole = true, now = true)?.isDivided)
    assertNull(shown(SearchScope.Album("a"), whole = true, now = true, mine = false))
    assertNull("the page is that filter", shown(SearchScope.Favorites, whole = true, now = true))
  }

  @Test
  fun `options wait for their list, five stars always`() {
    assertEquals(
      listOf(SearchWidgetId.People, SearchWidgetId.When, SearchWidgetId.Places, SearchWidgetId.Tags, SearchWidgetId.Camera),
      SearchWidget.all.filter { it.options(Options()) == null }.map { it.id },
    )
    assertEquals(listOf(null, null, 2, null, 1), SearchWidgetId.Rating.descriptor.options(loaded)!!.map { it.count })
    assertEquals(listOf(6, 3), SearchWidgetId.MediaType.descriptor.options(loaded)!!.map { it.count })
    assertEquals(listOf(null, SearchSymbol.Pets), SearchWidgetId.People.descriptor.options(loaded)!!.map { it.symbol })
    assertEquals(listOf("Japan", "Japan\u001FKyoto"), SearchWidgetId.Places.descriptor.options(loaded)!!.map { it.id })
    assertEquals(listOf(null, "Japan"), SearchWidgetId.Places.descriptor.options(loaded)!!.map { it.parent })
    assertEquals(listOf("Sony", "Sony\u001FA7"), SearchWidgetId.Camera.descriptor.options(loaded)!!.map { it.id })
    assertEquals(listOf("2024", "2023"), SearchWidgetId.When.descriptor.options(loaded)!!.map { it.id })
    assertEquals(listOf("image", "video"), SearchWidgetId.MediaType.descriptor.options(loaded)!!.map { it.id })
    assertEquals(listOf("inAlbum", "notInAlbum"), SearchWidgetId.Albums.descriptor.options(loaded)!!.map { it.id })
  }

  @Test
  fun `When's option ids are a year, a month without a zero, a decade`() {
    val w = SearchWidgetId.When.descriptor
    fun choose(id: String) = w.select(WidgetOption(id, WidgetText.Verbatim(id)), Filters()).date
    assertEquals(DateFilter.Year(2024), choose("2024"))
    assertEquals(DateFilter.Month(2024, 6), choose("2024-6"))
    assertEquals(DateFilter.Decade(2020), choose("2020s"))
    assertEquals(setOf("2024-6"), w.selected(Filters(date = DateFilter.Month(2024, 6))))
    assertEquals(setOf("2020s"), w.selected(Filters(date = DateFilter.Decade(2020))))
    assertEquals(emptySet<String>(), w.selected(Filters(date = DateFilter.Quick(QuickRange.Today))))
  }

  @Test
  fun `tokens are one per value, in the catalogue's order, and go one by one`() {
    var state = SearchState(filters = samples[0])
    val tokens = state.tokens(SearchScope.Photos())
    assertEquals(
      listOf(
        WidgetText.Verbatim("Anna"), WidgetText.Verbatim("Ben"), WidgetText.Date(DateFilter.Year(2024)), WidgetText.Verbatim("Kyoto"),
        WidgetText.Key("favorites"), WidgetText.Key("filter_sheet_media_videos"), WidgetText.Key("archived"), WidgetText.Stars(3),
        WidgetText.Verbatim("#beach"), WidgetText.Verbatim("#food"), WidgetText.Verbatim("A7"), WidgetText.Verbatim("“menu”"),
        WidgetText.Verbatim("“IMG”"), WidgetText.Verbatim("“dinner”"), WidgetText.Key("filter_has_no_album"), WidgetText.Key("filter_unidentified_people"),
      ),
      tokens.map { it.text },
    )
    assertEquals("a", tokens.first().face?.id)
    assertEquals("a", SearchWidgetId.People.descriptor.activeFace(state.filters)?.id)
    // A page's own value is no token: it cannot be removed.
    assertTrue(state.tokens(SearchScope.Place("Kyoto")).none { it.widget == SearchWidgetId.Places })
    state = state.remove(tokens[0])
    assertEquals(listOf("Ben"), state.filters.people.map { it.name })
    state = state.remove(tokens[12])
    assertEquals(TextFilters(ocr = "menu", description = "dinner"), state.filters.text)
    for (token in state.tokens(SearchScope.Photos())) state = state.remove(token)
    assertTrue(state.filters.isEmpty && state.tokens(SearchScope.Photos()).isEmpty())
  }

  @Test
  fun `the active symbol`() {
    assertEquals(SearchWidget.all.map { it.symbol }, SearchWidget.all.map { it.symbol(Filters()) })
    val f = Filters(favoritesOnly = true, minRating = 2, media = MediaFilter.Videos)
    assertEquals(
      listOf(SearchSymbol.FavoriteFilled, SearchSymbol.StarFilled, SearchSymbol.Videocam),
      listOf(SearchWidgetId.Favorites, SearchWidgetId.Rating, SearchWidgetId.MediaType).map { it.descriptor.symbol(f) },
    )
    assertEquals(SearchSymbol.Image, SearchWidgetId.MediaType.descriptor.symbol(f.copy(media = MediaFilter.Photos)))
  }

  @Test
  fun `the count without is only what a list can tell`() {
    assertEquals(listOf(null, 9, null, null, 9, null, null, null, null, null, null, null, null), SearchWidget.all.map { it.countWithout(loaded) })
    assertTrue(SearchWidget.all.all { it.countWithout(Options()) == null })
    // A type the server did not count: it cannot tell.
    assertNull(SearchWidgetId.MediaType.descriptor.countWithout(loaded.copy(mediaTypes = listOf(MediaTypeOption(SearchKind.Image, null)))))
  }

  @Test
  fun `nothing matches offers the two that bring most back, then the catalogue's order`() {
    val state = SearchState(filters = Filters(date = DateFilter.Year(2024), media = MediaFilter.Videos, favoritesOnly = true))
    assertEquals(listOf(SearchWithout(SearchWidgetId.When, 9), SearchWithout(SearchWidgetId.MediaType, 9)), state.withouts(SearchScope.Photos(), loaded))
    val fewer = loaded.copy(months = listOf(MonthCount(2024, 1, 2)))
    assertEquals(listOf(SearchWidgetId.MediaType, SearchWidgetId.When), state.withouts(SearchScope.Photos(), fewer).map { it.widget })
    // A page that fixes Photo or video does not offer it.
    assertEquals(listOf(SearchWidgetId.When), state.withouts(SearchScope.Videos, loaded).map { it.widget })
    assertEquals(emptyList<SearchWithout>(), state.withouts(SearchScope.Photos(), Options()))
  }

  @Test
  fun `clear all shows from two, the query counts, a page's own person does not`() {
    val person = SearchScope.PersonalPerson("p", "Pia")
    assertFalse(SearchState().favoritesOnly(true).offersClearAll(person))
    assertTrue(SearchState().favoritesOnly(true).submit("dogs").offersClearAll(person))
    assertEquals(0, SearchState().activeFilterCount(person))
    assertTrue(SearchWidgetId.People.descriptor.isActive(Filters(), person))
  }

  @Test
  fun `only Photo or video and Rating are adjustable`() {
    assertEquals(listOf(SearchWidgetId.MediaType, SearchWidgetId.Rating), SearchWidget.all.filter { it.adjustable }.map { it.id })
  }

  @Test
  fun `server gates fail closed`() {
    // A widget of a newer server: its gate is a feature, and an answer without its dimension hides it.
    val lens = SearchWidgetId.Tags.descriptor.copy(needs = { "lensSearch" in it.features }, has = { _, _ -> null })
    val newer = gallery.copy(features = setOf("lensSearch"))
    fun state(c: SearchCapabilities, whole: SearchAvailability?) = lens.availability(Filters(), SearchScope.Photos(), c, whole, null)
    assertEquals(WidgetAvailability.Hidden, state(gallery, null))
    assertEquals(WidgetAvailability.Hidden, state(SearchCapabilities.Stock, null))
    assertEquals(WidgetAvailability.Available, state(newer, null))
    assertEquals(WidgetAvailability.Hidden, state(newer, everything))
    assertEquals(WidgetAvailability.Hidden, lens.availability(Filters(), SearchScope.Photos(), newer, null, everything))
    // A page that does not support it hides it, as one that fixes it does.
    val here = SearchWidgetId.Tags.descriptor.copy(supporting = { it is SearchScope.Photos })
    assertEquals(WidgetAvailability.Available, here.availability(Filters(), SearchScope.Photos(), newer, null, null))
    assertEquals(WidgetAvailability.Hidden, here.availability(Filters(), SearchScope.Favorites, newer, null, null))
    assertEquals(WidgetAvailability.Hidden, SearchWidgetId.Albums.descriptor.availability(Filters(), SearchScope.Album("a"), gallery, null, null))
    // Stock Immich lists nothing, so no widget that picks from the server's lists shows, nor "in an album", which it drops in silence.
    assertEquals(
      listOf(SearchWidgetId.Favorites, SearchWidgetId.MediaType, SearchWidgetId.Archived, SearchWidgetId.Rating, SearchWidgetId.Text, SearchWidgetId.Untagged),
      SearchState().widgets(scope = SearchScope.Photos(), capabilities = SearchCapabilities.Stock, options = Options.Unsupported, wholeScope = null).map { it.id },
    )
    // An older Gallery (no searchOptions) still has its lists, and Albums; unidentified people wait for a server that has them.
    assertEquals(SearchWidgetId.entries - SearchWidgetId.UnidentifiedPeople, SearchState().widgets(scope = SearchScope.Photos(), capabilities = gallery.copy(searchOptions = false, features = emptySet()), options = Options(), wholeScope = null).map { it.id })
  }

  @Test
  fun `unidentified people show where the server has them and a photo of the scope has one, on every page with a search`() {
    val widget = SearchWidgetId.UnidentifiedPeople.descriptor
    val none = availability { it.copy(hasUnidentifiedPeople = false) }
    val older = gallery.copy(features = emptySet())
    val pages = listOf(
      SearchScope.Photos(), SearchScope.Album("a"), SearchScope.SpaceAlbum("a"), SearchScope.Space("s"), SearchScope.PersonalPerson("p"),
      SearchScope.SpacePerson("s", "p"), SearchScope.Place("Kyoto"), SearchScope.Favorites, SearchScope.Archive("me"), SearchScope.Videos,
      SearchScope.RecentlyAdded("me"), SearchScope.RecentlyTaken("me"),
    )
    for (scope in pages) {
      val chosen = SearchState().unidentifiedPeople(true)
      assertEquals(true, paramsOf(scope, chosen, gallery, LocalDate.of(2026, 12, 27)).hasUnidentifiedPeople)
      assertEquals(null, paramsOf(scope, chosen, older, LocalDate.of(2026, 12, 27)).hasUnidentifiedPeople)
      assertEquals(WidgetAvailability.Available, widget.availability(Filters(), scope, gallery, everything, null))
      assertEquals(WidgetAvailability.Hidden, widget.availability(Filters(), scope, gallery, none, null))
      assertEquals(WidgetAvailability.Greyed, widget.availability(Filters(), scope, gallery, everything, none))
      assertEquals(WidgetAvailability.Hidden, widget.availability(Filters(), scope, older, null, null))
    }
  }

  @Test
  fun `empty for the whole scope is hidden, empty because of the others greyed, on always shown`() {
    val tags = SearchWidgetId.Tags.descriptor
    val noTags = availability { it.copy(hasTags = false) }
    assertEquals(WidgetAvailability.Hidden, tags.availability(Filters(), SearchScope.Photos(), gallery, noTags, null))
    assertEquals(WidgetAvailability.Greyed, tags.availability(Filters(), SearchScope.Photos(), gallery, everything, noTags))
    assertEquals(WidgetAvailability.Available, tags.availability(Filters(tags = listOf(TagPick("t", "x"))), SearchScope.Photos(), gallery, noTags, noTags))
    // Untagged: greyed under filters only when no tag is left in the scope at all.
    val untagged = SearchWidgetId.Untagged.descriptor
    assertEquals(WidgetAvailability.Hidden, untagged.availability(Filters(), SearchScope.Photos(), gallery, noTags, null))
    assertEquals(WidgetAvailability.Available, untagged.availability(Filters(), SearchScope.Photos(), gallery, everything, noTags))
    // Photo or video tells apart only where the scope has both.
    val media = SearchWidgetId.MediaType.descriptor
    val photosOnly = availability { it.copy(hasVideos = false) }
    assertEquals(WidgetAvailability.Hidden, media.availability(Filters(), SearchScope.Photos(), gallery, photosOnly, null))
    assertEquals(WidgetAvailability.Available, media.availability(Filters(), SearchScope.Photos(), gallery, everything, photosOnly))
  }
}
