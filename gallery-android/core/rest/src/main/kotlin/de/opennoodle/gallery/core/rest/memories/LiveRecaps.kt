package de.opennoodle.gallery.core.rest.memories

import de.opennoodle.gallery.core.api.Recap
import de.opennoodle.gallery.core.api.RecapList
import de.opennoodle.gallery.core.api.RecapPage
import de.opennoodle.gallery.core.api.RecapPeriod
import de.opennoodle.gallery.core.api.RecapPerson
import de.opennoodle.gallery.core.api.RecapPhoto
import de.opennoodle.gallery.core.api.RecapPlace
import de.opennoodle.gallery.core.api.Recaps
import de.opennoodle.gallery.core.api.ServerMemoryPhoto
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.bool
import de.opennoodle.gallery.core.rest.double
import de.opennoodle.gallery.core.rest.id
import de.opennoodle.gallery.core.rest.int
import de.opennoodle.gallery.core.rest.json
import de.opennoodle.gallery.core.rest.rows
import de.opennoodle.gallery.core.rest.text
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.time.DateTimeException
import java.time.LocalDate
import kotlin.math.abs

/**
 * `GET /recaps`, read by hand and leniently, as the memories are: what cannot be read is missing, and a page without what it is about is
 * left out.
 */
class LiveRecaps(private val sessions: SessionPort, private val transport: (Session) -> HttpTransport) : Recaps {
  private val known = MutableStateFlow(RecapList())
  override val list: StateFlow<RecapList> = known

  private val session: Session? get() = (sessions.state.value as? SessionState.Active)?.session

  override suspend fun refresh() {
    val session = session ?: return
    try {
      // Never into the list of whoever signs in next.
      sessions.run(session, { list(session) }) { known.value = it }
    } catch (_: AppException) {
      // The memories below are what the page is for: nothing says that this failed.
    }
  }

  /** The session has ended. */
  fun forget() {
    known.value = RecapList()
  }

  private suspend fun list(session: Session): RecapList {
    val json = try {
      get(session, PATH)
    } catch (e: AppException) {
      // An older server, or stock Immich.
      if (e.error == AppError.Gone || e.error == AppError.Unsupported) return RecapList()
      throw e
    }
    val me = session.account.userId
    val years = json.rows("years").take(MOST).mapNotNull { row -> row.int("year")?.let { RecapList.Year(it, row.int("count") ?: 0, row.photo("asset", me)) } }
    return RecapList(years, json.int("allTimeCount") ?: 0)
  }

  override suspend fun recap(year: Int?): Recap? {
    val session = session ?: return null
    return try {
      read(get(session, PATH + (year?.toString() ?: "all-time")), year, session.account.userId)
    } catch (_: AppException) {
      null
    }
  }

  private suspend fun get(session: Session, path: List<String>): JsonObject =
    transport(session).json("GET", path) as? JsonObject ?: throw AppException(AppError.Unreachable)

  internal companion object {
    private val PATH = listOf("recaps")

    /** Of anything the server lists. */
    private const val MOST = 400
    private val COLOR = Regex("#[0-9a-fA-F]{6}")

    /** [me]: whose photos these are. A recap is only ever of one's own. */
    fun read(json: JsonObject, year: Int?, me: RemoteId): Recap {
      val recap = Recap(
        year,
        count = json.int("count") ?: 0,
        previousCount = json.int("previousCount"),
        videoSeconds = json.double("videoSeconds") ?: 0.0,
        periods = json.rows("periods").take(MOST).mapNotNull { row -> row.int("period")?.let { RecapPeriod(it, row.int("count") ?: 0, row.photo("asset", me)) } },
        dayCount = json.int("dayCount") ?: 0,
        days = json.list("days").mapNotNull(::day),
        longestStreak = json.row("longestStreak")?.int("days"),
        longestBreak = json.row("longestBreak")?.int("days"),
        busiestDay = json.row("busiestDay")?.let { row -> day(row["date"])?.let { Recap.BusiestDay(it, row.int("count") ?: 0, row.line("city"), row.photo("asset", me)) } },
        hours = json.list("hours").mapNotNull { (it as? JsonPrimitive)?.intOrNull }.takeIf { it.size == 24 }.orEmpty(),
        countryCount = json.list("countries").size,
        cityCount = json.int("cityCount") ?: 0,
        kilometers = json.int("distanceKm") ?: 0,
        tripCount = json.int("tripCount") ?: 0,
        home = json.row("home")?.let { place(it, me) },
        places = json.places("places", me),
        furthest = json.row("furthest")?.let { place(it, me) },
        newPlaces = json.places("newPlaces", me),
        newPlaceCount = json.int("newPlaceCount") ?: 0,
        returnedPlaces = json.places("returnedPlaces", me),
        people = json.people("people"),
        pets = json.people("pets"),
        newPeople = json.people("newPeople"),
        newPeopleCount = json.int("newPeopleCount") ?: 0,
        pair = json.row("pair")?.let { row -> row.people("people").takeIf { it.size == 2 }?.let { (a, b) -> Recap.Pair(a, b, row.int("count") ?: 0, row.photo("asset", me)) } },
        biggestGroup = json.row("biggestGroup")?.let { row -> row.photo("asset", me)?.let { Recap.Group(row.int("people") ?: 0, it) } },
        cameras = json.rows("cameras").take(MOST).mapNotNull { row -> row.line("name")?.let { Recap.Camera(it, row.int("count") ?: 0) } },
        milestones = json.rows("milestones").take(MOST).mapNotNull { row -> row.int("number")?.let { number -> row.photo("asset", me)?.let { Recap.Milestone(number, it) } } },
        firstPhoto = json.photo("firstAsset", me),
        lastPhoto = json.photo("lastAsset", me),
        colors = json.list("colors").mapNotNull { (it as? JsonPrimitive)?.content?.takeIf(COLOR::matches)?.drop(1)?.toInt(16) },
      )
      val names = json.list("pages").mapNotNull { (it as? JsonPrimitive)?.content }
      return recap.copy(pages = names.mapNotNull { name -> RecapPage.entries.firstOrNull { it.wire == name } }.filter(recap::has))
    }

    private fun JsonObject.list(name: String): List<JsonElement> = (get(name) as? JsonArray).orEmpty().take(MOST)
    private fun JsonObject.row(name: String) = get(name) as? JsonObject
    private fun JsonObject.line(name: String) = text(name)?.let { ServerText.line(it) }?.ifEmpty { null }
    private fun JsonObject.places(name: String, me: RemoteId) = rows(name).take(MOST).mapNotNull { place(it, me) }
    private fun JsonObject.people(name: String) = rows(name).take(MOST).mapNotNull(::person)

    private fun JsonObject.photo(name: String, me: RemoteId): RecapPhoto? {
      val row = row(name) ?: return null
      return RecapPhoto(
        ServerMemoryPhoto(row.id("id") ?: return null, me, isVideo = row.text("type") == "VIDEO", thumbHash = row.text("thumbhash")?.take(100)), day(row["date"]) ?: return null,
      )
    }

    /** `YYYY-MM-DD`. */
    private fun day(json: JsonElement?): LocalDate? = (json as? JsonPrimitive)?.takeIf { it.isString }?.content?.let {
      try {
        LocalDate.parse(it)
      } catch (_: DateTimeException) {
        null
      }
    }

    private fun place(json: JsonObject, me: RemoteId): RecapPlace? {
      val latitude = json.double("latitude")?.takeIf { abs(it) <= 90 } ?: return null
      val longitude = json.double("longitude")?.takeIf { abs(it) <= 180 } ?: return null
      return RecapPlace(
        json.line("country"), json.line("city"), latitude, longitude, json.int("count") ?: 0, day(json["firstDate"]),
        json.list("years").mapNotNull { (it as? JsonPrimitive)?.intOrNull }, json.int("distanceKm"), json.photo("asset", me),
      )
    }

    private fun person(json: JsonObject): RecapPerson? = RecapPerson(
      json.id("id") ?: return null, json.line("name") ?: return null, json.bool("isPet") ?: false, json.int("count") ?: 0, json.int("days") ?: 0, day(json["firstDate"]),
    )
  }
}

/** Whether what the page is about came with it. */
private fun Recap.has(page: RecapPage): Boolean = when (page) {
  RecapPage.Cover, RecapPage.Records, RecapPage.Poster -> true
  RecapPage.Count, RecapPage.Periods -> periods.isNotEmpty()
  RecapPage.First -> firstPhoto != null
  RecapPage.Days -> year != null
  RecapPage.BusiestDay -> busiestDay?.photo != null
  RecapPage.Map -> places.isNotEmpty()
  RecapPage.Furthest -> furthest?.photo != null
  RecapPage.NewPlaces -> newPlaces.isNotEmpty()
  RecapPage.ReturnedPlaces -> returnedPlaces.isNotEmpty()
  RecapPage.People -> people.isNotEmpty()
  RecapPage.Pets -> pets.isNotEmpty()
  RecapPage.NewPeople -> newPeople.isNotEmpty()
  RecapPage.Pair -> pair?.photo != null
  RecapPage.Group -> biggestGroup != null
  RecapPage.Hours -> hours.any { it > 0 }
  RecapPage.Cameras -> cameras.isNotEmpty()
  RecapPage.Milestones -> milestones.isNotEmpty()
  RecapPage.Ends -> firstPhoto != null && lastPhoto != null
  RecapPage.Colors -> colors.isNotEmpty()
}
