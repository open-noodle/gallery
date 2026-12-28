package de.opennoodle.gallery.core.rest.memories

import de.opennoodle.gallery.core.api.Recap
import de.opennoodle.gallery.core.api.RecapList
import de.opennoodle.gallery.core.api.RecapPage
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.Server
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.util.Locale
import java.util.UUID

/** The same cases as the iOS app's `RecapCallsTests`. */
class LiveRecapsTest {
  private val me = RemoteId(1, 1)

  private fun uuid(n: Int) = UUID(0, n.toLong()).toString()
  private fun id(n: Int) = RemoteId.parse(uuid(n))!!
  private fun asset(n: Int, date: String = "2025-07-04") = """{"id":"${uuid(n)}","type":"IMAGE","date":"$date","thumbhash":"1QcSHQRnh493V4dIh4eXh1h4kJUI"}"""
  private fun place(city: String, more: String = "") =
    """{"country":"France","city":"$city","latitude":48.08,"longitude":7.36,"count":9,"days":2,"firstDate":"2025-07-04","years":[2023,2025],"distanceKm":610$more}"""

  private fun person(n: Int, name: String, pet: Boolean = false) = """{"id":"${uuid(n)}","name":"$name","isPet":$pet,"count":12,"days":5,"firstDate":"1969-12-30"}"""

  private fun answering(answer: (String) -> Pair<Int, String>, block: suspend (Server, LiveRecaps) -> Unit) = runBlocking {
    Server(me).use { server ->
      server.answering(answer)
      withTimeout(20_000) { block(server, LiveRecaps(server.sessions, server.transport)) }
    }
  }

  private fun recap(json: String, year: Int? = 2025): Recap {
    var found: Recap? = null
    answering({ 200 to json }) { _, recaps -> found = recaps.recap(year) }
    return found!!
  }

  @Test
  fun `the years come with their covers, and all time with its count`() = answering({
    200 to """{"years":[{"year":2025,"count":1302,"asset":${asset(7)}},{"year":2024,"count":88,"asset":null},{"count":1}],"allTimeCount":10796,"since":"2009-05-01"}"""
  }) { server, recaps ->
    assertEquals(RecapList(), recaps.list.value)
    recaps.refresh()
    val list = recaps.list.value
    assertEquals(listOf(2025 to 1302, 2024 to 88), list.years.map { it.year to it.count })
    assertEquals(10796, list.allTimeCount)
    assertEquals(id(7), list.years[0].cover!!.details.ref.remote)
    assertNull(list.years[1].cover)
    assertEquals(listOf("GET /recaps"), server.calls.toList())
  }

  /** An older Gallery and stock Immich do not know the address. */
  @Test
  fun `a server without recaps has none`() {
    for (message in listOf("Cannot GET /api/recaps", "Not Found")) answering({ 404 to """{"message":"$message"}""" }) { _, recaps ->
      recaps.refresh()
      assertEquals(RecapList(), recaps.list.value)
    }
  }

  @Test
  fun `what was known stays while the server is away, and goes with the session`() {
    var isThere = true
    answering({ if (isThere) 200 to """{"years":[{"year":2025,"count":3}],"allTimeCount":3}""" else 503 to "" }) { _, recaps ->
      recaps.refresh()
      isThere = false
      recaps.refresh()
      assertEquals(listOf(2025), recaps.list.value.years.map { it.year })
      assertNull("and a recap cannot be had", recaps.recap(2025))
      recaps.forget()
      assertEquals(RecapList(), recaps.list.value)
    }
  }

  @Test
  fun `nobody signed in asks for nothing`() = answering({ 200 to "{}" }) { server, recaps ->
    server.sessions.signOut()
    recaps.refresh()
    assertNull(recaps.recap(2025))
    assertEquals(emptyList<String>(), server.calls.toList())
  }

  @Test
  fun `a year and all time have addresses of their own, in digits whatever the language`() {
    val before = Locale.getDefault()
    try {
      Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"))
      answering({ 200 to "{}" }) { server, recaps ->
        assertEquals(2025, recaps.recap(2025)!!.year)
        assertNull(recaps.recap(null)!!.year)
        assertEquals(listOf("GET /recaps/2025", "GET /recaps/all-time"), server.calls.toList())
      }
    } finally {
      Locale.setDefault(before)
    }
  }

  @Test
  fun `a page of a later server is left out, and so is one without what it is about`() {
    val found = recap("""{"pages":["cover","weather","people","pair","hours","poster",7],"people":[${person(3, "Ada")}],"hours":[1,2]}""")
    assertEquals(listOf(RecapPage.Cover, RecapPage.People, RecapPage.Poster), found.pages)
  }

  @Test
  fun `everything is read`() {
    val pages = RecapPage.entries.joinToString(",") { "\"${it.wire}\"" }
    val found = recap(
      """
      {"year":2025,"pages":[$pages],"count":1302,"previousCount":1000,"videoSeconds":4200.5,
      "periods":[{"period":1,"count":30,"asset":null},{"period":7,"count":400,"asset":${asset(7)}}],"dayCount":180,"days":["2025-01-01","2025-07-04","someday"],
      "longestStreak":{"start":"2025-07-01","end":"2025-07-14","days":14},"longestBreak":{"start":"2025-02-01","end":"2025-02-09","days":9},
      "busiestDay":{"date":"2025-07-04","count":96,"city":"Vík","asset":${asset(8)}},"hours":[${(0 until 24).joinToString(",")}],"countries":["Iceland","France"],"cityCount":9,
      "distanceKm":7800,"tripCount":3,"home":${place("Hamburg")},"places":[${place("Colmar")},{"latitude":120,"longitude":0}],"furthest":${place("Vík", ""","asset":${asset(9)}""")},
      "newPlaces":[${place("Flåm")}],"newPlaceCount":4,"returnedPlaces":[${place("Colmar")}],"people":[${person(3, "Ada")}],"pets":[${person(4, "Rex", pet = true)}],
      "newPeople":[${person(5, "Bo")}],"newPeopleCount":2,"pair":{"people":[${person(3, "Ada")},${person(5, "Bo")}],"count":31,"asset":${asset(10)}},
      "biggestGroup":{"people":11,"asset":${asset(11)}},"cameras":[{"name":"Pixel 9","count":800}],"milestones":[{"number":10000,"asset":${asset(12)}}],
      "firstAsset":${asset(13, "2025-01-01")},"lastAsset":${asset(14, "2025-12-31")},"colors":["#0a0b0c","red"]}
      """,
    )
    assertEquals(RecapPage.entries.toList(), found.pages)
    assertEquals(listOf(1302, 1000, 180, 14, 9), listOf(found.count, found.previousCount, found.dayCount, found.longestStreak, found.longestBreak))
    assertEquals(4200.5, found.videoSeconds, 0.0)
    assertEquals(listOf(1 to false, 7 to true), found.periods.map { it.period to (it.photo != null) })
    assertEquals(listOf(LocalDate.of(2025, 1, 1), LocalDate.of(2025, 7, 4)), found.days)
    assertEquals(LocalDate.of(2025, 7, 4) to "Vík", found.busiestDay!!.let { it.day to it.city })
    assertEquals((0 until 24).toList(), found.hours)
    assertEquals(listOf(2, 9, 7800, 3), listOf(found.countryCount, found.cityCount, found.kilometers, found.tripCount))
    assertEquals("Hamburg", found.home!!.city)
    assertEquals("a place that is nowhere is none", listOf("Colmar"), found.places.map { it.city })
    assertEquals(610, found.furthest!!.kilometers)
    assertEquals(listOf(2023, 2025), found.returnedPlaces.single().years)
    assertEquals("Flåm" to 4, found.newPlaces.single().city to found.newPlaceCount)
    assertEquals("older than 1970 is a day too", LocalDate.of(1969, 12, 30), found.people.single().firstDay)
    assertEquals(listOf("Rex" to true), found.pets.map { it.name to it.isPet })
    assertEquals("Bo" to 2, found.newPeople.single().name to found.newPeopleCount)
    assertEquals(listOf("Ada", "Bo", "31"), found.pair!!.let { listOf(it.first.name, it.second.name, "${it.count}") })
    assertEquals(11, found.biggestGroup!!.people)
    assertEquals(listOf(Recap.Camera("Pixel 9", 800)), found.cameras)
    assertEquals(10000, found.milestones.single().number)
    assertEquals(1 to 12, found.firstPhoto!!.day.monthValue to found.lastPhoto!!.day.monthValue)
    assertEquals(listOf(0x0A0B0C), found.colors)
    assertNotNull(found.lastPhoto!!.details.thumbHash)
    assertEquals("they are one's own", me, found.lastPhoto!!.details.owner)
  }
}
