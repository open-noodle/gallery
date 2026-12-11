package de.opennoodle.gallery.feature.search

import de.opennoodle.gallery.core.rest.search.CameraMakeOption
import de.opennoodle.gallery.core.rest.search.CameraModelOption
import de.opennoodle.gallery.core.rest.search.CityOption
import de.opennoodle.gallery.core.rest.search.CountryOption
import de.opennoodle.gallery.core.rest.search.MonthCount
import de.opennoodle.gallery.core.rest.search.OptionsPart
import de.opennoodle.gallery.core.rest.search.PersonOption
import de.opennoodle.gallery.core.rest.search.SearchAvailability
import de.opennoodle.gallery.core.rest.search.SearchBucket
import de.opennoodle.gallery.core.rest.search.SearchCapabilities
import de.opennoodle.gallery.core.rest.search.SearchDimension
import de.opennoodle.gallery.core.rest.search.SearchHit
import de.opennoodle.gallery.core.rest.search.SearchOrder
import de.opennoodle.gallery.core.rest.search.SearchPage
import de.opennoodle.gallery.core.rest.search.SearchParams
import de.opennoodle.gallery.core.rest.search.SearchServer
import de.opennoodle.gallery.core.rest.search.TagOption
import kotlinx.coroutines.CompletableDeferred
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * A small library that counts and narrows as a Gallery does, for the quick bar and the pickers: 40 photos; Anna on 30 of them, Ben on
 * 12, Ella on 5 and Rex the dog on 3. Anna and Ben are together on 4, and Ella is never with Anna. 2024 has June (36) and 2023 January
 * (4); Japan holds Kyoto and Tokyo, Portugal Lisbon. Each list leaves out its own filter, as the server's options do. Pia is a person
 * of a space shown in the timeline: on 8, 3 of them with Anna; inside her space she is its own bare id. As Gallery does, a space's
 * search refuses people, albums, shared spaces or partners beside its `spaceId`, and any but its own bare person ids.
 */
internal class LibraryServer(
  /** Without it `/search/smart` answers 400, as a server with smart search off does. */
  private val smartSearch: Boolean = true,
  /** What `/search/smart` answers while asked: false fails it, as the server's 400 does. */
  var answers: Boolean = true,
) : SearchServer {
  /** Every request, counted: the pickers must add none. */
  val requests = AtomicInteger()

  /** Every `/search/smart` request's query, in order. */
  val smartAsked = java.util.concurrent.CopyOnWriteArrayList<String?>()

  /** Every request for results' parameters, in order: what a grid asked. */
  val asked = java.util.concurrent.CopyOnWriteArrayList<SearchParams>()

  /** Holds the lists back until completed, to see them loading. */
  var lists: CompletableDeferred<Unit>? = null

  override suspend fun capabilities(): SearchCapabilities {
    requests.incrementAndGet()
    return SearchCapabilities(isGallery = true, searchOptions = true, localTakenRange = true, smartSearch = smartSearch)
  }

  private fun people(params: SearchParams) = params.personIds.orEmpty().toSet() + params.spacePersonIds.orEmpty()

  /** How many photos [params] leaves. */
  fun count(params: SearchParams): Int {
    val with = people(params).map { it.substringAfter(':') }.toSet()
    var n = when {
      with.isEmpty() -> 40
      with == setOf("a1") -> 30
      with == setOf("b1") -> 12
      with == setOf("e1") -> 5
      with == setOf("r1") -> 3
      with == setOf("a1", "b1") -> 4
      with == setOf("p1") -> 8
      with == setOf("a1", "p1") -> 3
      else -> 0
    }
    if (params.country == "Japan") n = minOf(n, if (params.city == "Kyoto") 2 else 6)
    if (params.country == "Portugal") n = minOf(n, 1)
    return n
  }

  /** What the server answers 400 to, as Gallery's search does: a space's scope takes nothing that widens or names others. */
  private fun refuse(params: SearchParams) {
    if (params.spaceId == null) return
    require(params.personIds == null && params.albumId == null && params.withSharedSpaces == null && params.withPartners == null) { "400: $params" }
    require(params.spacePersonIds.orEmpty().none { ':' in it }) { "400: $params" }
  }

  override suspend fun options(params: SearchParams, dimensions: Set<SearchDimension>): OptionsPart {
    requests.incrementAndGet()
    refuse(params)
    if (dimensions.isEmpty()) {
      return OptionsPart(availability = SearchAvailability(true, true, true, true, true, true, true, true, true, true, true), total = count(params))
    }
    lists?.await()
    val chosen = people(params).map { it.substringAfter(':') }.toSet()
    val others = params.copy(personIds = null, spacePersonIds = null)
    fun with(id: String) = count(others.copy(personIds = (chosen + id).map { "person:$it" }))
    return when (dimensions.single()) {
      SearchDimension.Total -> OptionsPart(total = count(params))
      SearchDimension.Time -> OptionsPart(months = listOf(MonthCount(2024, 6, count(params) * 9 / 10), MonthCount(2023, 1, count(params) - count(params) * 9 / 10)))
      SearchDimension.People -> OptionsPart(
        people = listOf(
          PersonOption("person:a1", "Anna", with("a1"), profileId = "a1", profileType = "user-person", isPet = false),
          PersonOption("person:b1", "Ben", with("b1"), profileId = "b1", profileType = "user-person", isPet = false),
          PersonOption("person:e1", "Ella", with("e1"), profileId = "e1", profileType = "user-person", isPet = false),
          PersonOption("person:r1", "Rex", with("r1"), profileId = "r1", profileType = "user-person", isPet = true),
          PersonOption("space-person:p1", "Pia", with("p1"), profileId = "p1", profileType = "space-person", profileSpaceId = PIA_SPACE, isPet = false),
        ).let { all ->
          // A space lists its own people, by bare id.
          if (params.spaceId == null) all else listOf(PersonOption("p1", "Pia", with("p1"), profileId = "p1", profileType = "space-person", profileSpaceId = params.spaceId, isPet = false))
        },
      )
      SearchDimension.Tags -> OptionsPart(tags = listOf(TagOption("t1", "kyoto-trip", 6), TagOption("t2", "family", 20)))
      SearchDimension.Places -> {
        val rest = params.copy(country = null, city = null)
        OptionsPart(
          countries = listOf(
            CountryOption("Japan", minOf(count(rest), 6), listOf(CityOption("Tokyo", minOf(count(rest), 4)), CityOption("Kyoto", minOf(count(rest), 2)))),
            CountryOption("Portugal", minOf(count(rest), 1), listOf(CityOption("Lisbon", minOf(count(rest), 1)))),
          ),
        )
      }
      SearchDimension.Cameras -> OptionsPart(cameras = listOf(CameraMakeOption("Fujifilm", 10, listOf(CameraModelOption("X100V", 10)))))
      SearchDimension.Ratings -> OptionsPart(ratings = (1..5).map { de.opennoodle.gallery.core.rest.search.RatingOption(it, 2) })
      SearchDimension.MediaTypes -> OptionsPart(mediaTypes = emptyList())
    }
  }

  override suspend fun fallbackOptions(params: SearchParams) = OptionsPart()
  override suspend fun fallbackCities(params: SearchParams, country: String) = emptyList<CityOption>()

  override suspend fun timeBuckets(params: SearchParams, order: SearchOrder, byUpload: Boolean): List<SearchBucket> {
    requests.incrementAndGet()
    refuse(params)
    asked += params
    return listOf(SearchBucket("2024-06-01", count(params))).filter { it.count > 0 }
  }

  override suspend fun timeBucket(params: SearchParams, month: String, order: SearchOrder, byUpload: Boolean): List<SearchHit> {
    requests.incrementAndGet()
    val noon = LocalDate.of(2024, 6, 1).atStartOfDay().toEpochSecond(ZoneOffset.UTC) * 1000
    return List(count(params)) { SearchHit(UUID(0x5000L, it.toLong()).toString(), null, false, noon, false, null, null, null, "timeline", 1f, takenAt = noon) }
  }

  override suspend fun smart(params: SearchParams, page: Int, order: SearchOrder, size: Int): SearchPage {
    requests.incrementAndGet()
    smartAsked += params.query
    if (!smartSearch || !answers) throw de.opennoodle.gallery.core.model.AppException(de.opennoodle.gallery.core.model.AppError.Validation("Smart search is not enabled"))
    return SearchPage(emptyList(), null)
  }
  override suspend fun metadata(params: SearchParams, page: Int, order: SearchOrder, size: Int) = SearchPage(emptyList(), null)
  override suspend fun statistics(params: SearchParams): Int? = null
}

/** Pia's space, which the timeline shows. */
internal const val PIA_SPACE = "00000000-0000-0077-0000-000000000002"
