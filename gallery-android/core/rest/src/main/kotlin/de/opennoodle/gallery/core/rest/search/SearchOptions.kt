package de.opennoodle.gallery.core.rest.search

/** The lists one `POST /search/options` can ask for, after availability. Their order is the order they are asked in. */
enum class SearchDimension(val wire: String) {
  Total("total"), Time("time"), People("people"), Tags("tags"), Places("places"), Cameras("cameras"), Ratings("ratings"), MediaTypes("mediaTypes")
}

/** Whether each list has an option for the whole scope, ignoring its own filter (#910), and the flags of the filters. */
data class SearchAvailability(
  val hasAssets: Boolean,
  val hasPeople: Boolean,
  val hasTags: Boolean,
  val hasPlaces: Boolean,
  val hasCameras: Boolean,
  val hasRatings: Boolean,
  val hasImages: Boolean,
  val hasVideos: Boolean,
  val hasFavorites: Boolean,
  val hasAssetsInAlbum: Boolean,
  val hasAssetsNotInAlbum: Boolean,
  /** Whether a favourite another member shares with a space matches; false from a server that does not say. */
  val hasSharedFavorites: Boolean = false,
  /** False from a server that does not say. */
  val hasUnidentifiedPeople: Boolean = false,
)

/**
 * [filterId] is what goes out: a `person:` / `space-person:` token where the scope shares people, a bare id in an owner or space
 * scope. Never the answer's `id` of an older server. [profileType] (`user-person` or `space-person`) and [profileSpaceId] route the
 * face, so a space's person never reaches the owner's endpoint.
 */
data class PersonOption(
  val filterId: String,
  val name: String,
  val count: Int? = null,
  val isSelected: Boolean = false,
  val profileId: String? = null,
  val profileType: String? = null,
  val profileSpaceId: String? = null,
  /** Null from a server that does not say. */
  val isPet: Boolean? = null,
)

data class TagOption(val id: String, val value: String, val count: Int? = null, val isSelected: Boolean = false)

data class CityOption(val city: String, val count: Int? = null)

/** [cities] is null while an older server's are on their way. */
data class CountryOption(val country: String, val count: Int? = null, val cities: List<CityOption>? = null)

data class CameraModelOption(val model: String, val count: Int? = null)

/** [models] is null on an older server, which lists makes only. */
data class CameraMakeOption(val make: String, val count: Int? = null, val models: List<CameraModelOption>? = null)

data class RatingOption(val rating: Int, val count: Int? = null)

data class MediaTypeOption(val type: SearchKind, val count: Int? = null)

/** A month of local taken time. */
data class MonthCount(val year: Int, val month: Int, val count: Int)

/** One answer's worth of options: only what was asked for is there. */
data class OptionsPart(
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
)

/** What the server can do for search, from `GET /server/version` and `GET /server/features`. Unknown is no. */
data class SearchCapabilities(
  /** A Gallery: facet options, the fork's filters on `/timeline/buckets`. */
  val isGallery: Boolean,
  /** `POST /search/options`. An older Gallery has the suggestion lists instead. */
  val searchOptions: Boolean,
  /** Taken dates are wall-clock days with an end that is not included. */
  val localTakenRange: Boolean,
  /** Favorites may add partners and spaces with visibility unset, so the Favorites page searches what it shows. */
  val favoritesAcrossSpaces: Boolean = false,
  /** "Photos that look like". */
  val smartSearch: Boolean = false,
  /** Text written in photos. */
  val ocr: Boolean = false,
  /** A favorite is the viewer's own, so it may be asked for among partners' photos too. Before that a server refuses the two together. */
  val viewerFavorites: Boolean = true,
  /**
   * The `/server/features` answer's keys whose value is true, by their names there: what a widget's `requires` may test, so that a
   * later widget can wait for its server without a field here. Empty when it could not be read.
   */
  val features: Set<String> = emptySet(),
) {
  /** Can filter by faces without a name. An older server would ignore the filter and show every photo. */
  val unidentifiedPeople: Boolean get() = isGallery && UNIDENTIFIED_PEOPLE in features

  companion object {
    const val UNIDENTIFIED_PEOPLE = "unidentifiedPeople"
    val Stock = SearchCapabilities(isGallery = false, searchOptions = false, localTakenRange = false, viewerFavorites = false)
  }
}

/** A month of results. [month] is the server's `timeBucket`, the first day of it. */
data class SearchBucket(val month: String, val count: Int)

/**
 * One photo of the results, as far as the answer says. [localTime] is the wall clock where it was taken, as if it were UTC; null where
 * the answer had none. [takenAt] is the instant it was taken and [uploadedAt] the one it reached the server, where the answer says.
 */
class SearchHit(
  val id: String,
  val owner: String?,
  val isVideo: Boolean,
  val localTime: Long?,
  val isFavorite: Boolean,
  val thumbHash: ByteArray?,
  val durationMs: Long?,
  val livePhoto: String?,
  val visibility: String?,
  /** Width over height, where known. */
  val ratio: Float?,
  val name: String? = null,
  val takenAt: Long? = null,
  val uploadedAt: Long? = null,
)

class SearchPage(val hits: List<SearchHit>, val nextPage: Int?)
