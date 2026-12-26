package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.RemoteId
import java.time.LocalDate

// A year of photos in numbers and pictures. The server counts them when they are asked for, from the viewer's own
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
  /** From that year's home, where that is known. */
  val kilometers: Int? = null,
  val photo: RecapPhoto? = null,
) {
  fun isSamePlace(other: RecapPlace?) = other != null && city == other.city && country == other.country
}

/** A person or a pet of the viewer's own, with a name. [firstDay] is of the first photo of them in the whole library. */
data class RecapPerson(val id: RemoteId, val name: String, val isPet: Boolean = false, val count: Int = 0, val days: Int = 0, val firstDay: LocalDate? = null)

/** A month (1 to 12). */
data class RecapPeriod(val period: Int, val count: Int, val photo: RecapPhoto? = null)

/** The pages this app can draw, by the server's names. The server says which are worth showing; one it adds later is left out. */
enum class RecapPage(val wire: String) {
  Cover("cover"),
  Count("count"),
  Days("days"),
  BusiestDay("busiest_day"),
  Map("map"),
  Furthest("furthest"),
  NewPlaces("new_places"),
  People("people"),
  Pets("pets"),
  NewPeople("new_people"),
  Pair("pair"),
  Group("group"),
  Hours("hours"),
  Cameras("cameras"),
  Milestones("milestones"),
  Ends("ends"),
  Periods("periods"),
  Colors("colors"),
  Poster("poster"),
}

data class Recap(
  val year: Int,
  val pages: List<RecapPage> = emptyList(),
  val count: Int = 0,
  /** Of the year before. */
  val previousCount: Int? = null,
  val periods: List<RecapPeriod> = emptyList(),
  val dayCount: Int = 0,
  /** Those with a photo. */
  val days: List<LocalDate> = emptyList(),
  /** In days. */
  val longestStreak: Int? = null,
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

interface Recaps {
  /** Null when it cannot be had now. */
  suspend fun recap(year: Int): Recap?

  object None : Recaps {
    override suspend fun recap(year: Int): Recap? = null
  }
}
