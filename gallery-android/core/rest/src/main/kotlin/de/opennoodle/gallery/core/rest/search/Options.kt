package de.opennoodle.gallery.core.rest.search


/**
 * The options of one state, filled in as answers arrive (`search_options.model.dart`). A null list is on its way, unless its request
 * [failed]; an empty one is empty. Lists stay while a new round is asked, so nothing vanishes from under a finger.
 */
data class Options(
  /** False on stock Immich: no facets at all. */
  val facetsSupported: Boolean = true,
  /** False on an older Gallery, which has no counts. */
  val hasCounts: Boolean = true,
  /** Some part came from the server's cache while it refreshes; shown as it is. */
  val stale: Boolean = false,
  val availability: SearchAvailability? = null,
  val total: Int? = null,
  val months: List<MonthCount>? = null,
  val people: List<PersonOption>? = null,
  val hasUnnamedPeople: Boolean? = null,
  val tags: List<TagOption>? = null,
  val countries: List<CountryOption>? = null,
  val cameras: List<CameraMakeOption>? = null,
  val ratings: List<RatingOption>? = null,
  val mediaTypes: List<MediaTypeOption>? = null,
  val error: Throwable? = null,
  /** All of them when availability failed: none was asked. */
  val failed: Set<SearchDimension> = emptySet(),
  /** The question this round asks, and the lists it has answered so far. */
  val forState: SearchState? = null,
  val answered: Set<SearchDimension> = emptySet(),
) {
  /** Every list of this round is in, or failed. */
  val isSettled: Boolean get() = !facetsSupported || SearchDimension.entries.all { it in answered || it in failed }

  /**
   * People and tags are narrowed by their own filter too: whom and what a new answer lacks stays after its own, with nothing, so
   * that it is greyed rather than gone and the user sees what to switch to (`fixtures/search_typing`).
   */
  fun merge(part: OptionsPart, dimensions: Collection<SearchDimension> = emptyList()) = copy(
    answered = answered + dimensions,
    stale = stale || part.stale, availability = part.availability ?: availability, total = part.total ?: total, months = part.months ?: months,
    people = part.people?.keeping(people, { it.filterId }) { it.copy(count = 0, isSelected = false) } ?: people, hasUnnamedPeople = part.hasUnnamedPeople ?: hasUnnamedPeople, tags = part.tags?.keeping(tags, { it.id }) { it.copy(count = 0, isSelected = false) } ?: tags,
    countries = part.countries ?: countries, cameras = part.cameras ?: cameras, ratings = part.ratings ?: ratings, mediaTypes = part.mediaTypes ?: mediaTypes,
  )

  private fun <T> List<T>.keeping(before: List<T>?, id: (T) -> String, empty: (T) -> T): List<T> {
    val here = mapTo(HashSet(), id)
    return this + before.orEmpty().filter { id(it) !in here }.map(empty)
  }

  /** A new round: the lists stay, the stale mark and last round's error go. */
  fun restart(facetsSupported: Boolean, hasCounts: Boolean, state: SearchState? = forState) =
    copy(facetsSupported = facetsSupported, hasCounts = hasCounts, stale = false, error = null, failed = emptySet(), forState = state, answered = emptySet())

  fun withCities(country: String, cities: List<CityOption>) = copy(countries = countries?.map { if (it.country == country) it.copy(cities = cities) else it })

  fun withError(error: Throwable, dimensions: Collection<SearchDimension> = SearchDimension.entries) = copy(error = error, failed = failed + dimensions)

  private fun list(dimension: SearchDimension): Any? = when (dimension) {
    SearchDimension.Total -> total
    SearchDimension.Time -> months
    SearchDimension.People -> people
    SearchDimension.Tags -> tags
    SearchDimension.Places -> countries
    SearchDimension.Cameras -> cameras
    SearchDimension.Ratings -> ratings
    SearchDimension.MediaTypes -> mediaTypes
  }

  fun isPending(dimension: SearchDimension) = facetsSupported && list(dimension) == null && dimension !in failed

  fun hasFailed(dimension: SearchDimension) = list(dimension) == null && dimension in failed

  companion object {
    val Unsupported = Options(facetsSupported = false, hasCounts = false)
  }
}
