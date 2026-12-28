package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.time.LocalDate

// A year of photos, or all of them, in numbers and pictures. The server counts them when they are asked for, from the viewer's own
// timeline, and says which pages are worth showing. Nothing of it is kept on the phone.

/** [day]: when it was taken, there. */
data class RecapPhoto(val photo: ServerMemoryPhoto, val day: LocalDate) {
  val details: AssetDetails = photo.details()
}

data class RecapPlace(
  val country: String? = null,
  val city: String? = null,
  val latitude: Double,
  val longitude: Double,
  val count: Int = 0,
  val firstDay: LocalDate? = null,
  /** Years with a photo there. */
  val years: List<Int> = emptyList(),
  /** From that year's home, where that is known. */
  val kilometers: Int? = null,
  val photo: RecapPhoto? = null,
) {
  fun isSamePlace(other: RecapPlace?) = other != null && city == other.city && country == other.country
}

/** A person or a pet of the viewer's own, with a name. [firstDay] is of the first photo of them in the whole library. */
data class RecapPerson(val id: RemoteId, val name: String, val isPet: Boolean = false, val count: Int = 0, val days: Int = 0, val firstDay: LocalDate? = null)

/** A month (1 to 12) of a year, or a year of all time. */
data class RecapPeriod(val period: Int, val count: Int, val photo: RecapPhoto? = null)

/** The pages this app can draw, by the server's names. The server says which are worth showing; one it adds later is left out. */
enum class RecapPage(val wire: String) {
  Cover("cover"),
  Count("count"),
  First("first"),
  Days("days"),
  BusiestDay("busiest_day"),
  Map("map"),
  Furthest("furthest"),
  NewPlaces("new_places"),
  ReturnedPlaces("returned_places"),
  People("people"),
  Pets("pets"),
  NewPeople("new_people"),
  Pair("pair"),
  Group("group"),
  Hours("hours"),
  Records("records"),
  Cameras("cameras"),
  Milestones("milestones"),
  Ends("ends"),
  Periods("periods"),
  Colors("colors"),
  Poster("poster"),
}

data class Recap(
  /** Null: all time. */
  val year: Int?,
  val pages: List<RecapPage> = emptyList(),
  val count: Int = 0,
  /** Of the year before. */
  val previousCount: Int? = null,
  val videoSeconds: Double = 0.0,
  val periods: List<RecapPeriod> = emptyList(),
  val dayCount: Int = 0,
  /** Those with a photo. Empty for all time. */
  val days: List<LocalDate> = emptyList(),
  /** In days. */
  val longestStreak: Int? = null,
  val longestBreak: Int? = null,
  val busiestDay: BusiestDay? = null,
  /** Photos of each hour, 24 of them or none. */
  val hours: List<Int> = emptyList(),
  val countryCount: Int = 0,
  val cityCount: Int = 0,
  val kilometers: Int = 0,
  val tripCount: Int = 0,
  val home: RecapPlace? = null,
  val places: List<RecapPlace> = emptyList(),
  val furthest: RecapPlace? = null,
  val newPlaces: List<RecapPlace> = emptyList(),
  val newPlaceCount: Int = 0,
  val returnedPlaces: List<RecapPlace> = emptyList(),
  val people: List<RecapPerson> = emptyList(),
  val pets: List<RecapPerson> = emptyList(),
  val newPeople: List<RecapPerson> = emptyList(),
  val newPeopleCount: Int = 0,
  val pair: Pair? = null,
  val biggestGroup: Group? = null,
  val cameras: List<Camera> = emptyList(),
  val milestones: List<Milestone> = emptyList(),
  val firstPhoto: RecapPhoto? = null,
  val lastPhoto: RecapPhoto? = null,
  /** 0xRRGGBB. */
  val colors: List<Int> = emptyList(),
) {
  data class BusiestDay(val day: LocalDate, val count: Int, val city: String? = null, val photo: RecapPhoto? = null)
  data class Pair(val first: RecapPerson, val second: RecapPerson, val count: Int, val photo: RecapPhoto? = null)
  data class Group(val people: Int, val photo: RecapPhoto)
  data class Camera(val name: String, val count: Int)
  data class Milestone(val number: Int, val photo: RecapPhoto)
}

/** The recaps there are, the newest year first. */
data class RecapList(val years: List<Year> = emptyList(), val allTimeCount: Int = 0) {
  data class Year(val year: Int, val count: Int, val cover: RecapPhoto? = null)
}

interface Recaps {
  /** Empty until it is known, and where the server has none, which an older one and stock Immich never have. */
  val list: StateFlow<RecapList>

  /** Asks again. What was known stays when the server cannot be asked. */
  suspend fun refresh()

  /** A year's, or with none that of all time. Null when it cannot be had now. */
  suspend fun recap(year: Int?): Recap?

  object None : Recaps {
    override val list = MutableStateFlow(RecapList())
    override suspend fun refresh() = Unit
    override suspend fun recap(year: Int?): Recap? = null
  }
}
