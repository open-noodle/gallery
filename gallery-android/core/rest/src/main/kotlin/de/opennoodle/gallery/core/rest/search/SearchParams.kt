package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.core.api.LibraryView
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** `IMAGE` or `VIDEO` on the wire. */
enum class SearchKind(val wire: String) { Image("IMAGE"), Video("VIDEO") }

enum class SearchVisibility(val wire: String) { Timeline("timeline"), Archive("archive") }

/** Newest and Oldest by date; Relevance only while a query or a reference photo is set. */
enum class SearchOrder { Newest, Oldest, Relevance }

/**
 * The neutral parameters of one request: the screen's scope plus the filters (`mobile/lib/gallery/search/search_scope.dart`,
 * `SearchParams`). The calls of [SearchServer] turn it into the options body, the `/timeline/buckets` query or the `/search/smart`
 * body; a null field is never sent. Dates are already encoded for the server ([SearchDates]).
 */
data class SearchParams(
  val personIds: List<String>? = null,
  val spacePersonIds: List<String>? = null,
  val tagIds: List<String>? = null,
  /** `tagIds: null` on the wire: photos without a tag. Only bodies can say it. */
  val untagged: Boolean = false,
  val country: String? = null,
  val state: String? = null,
  val city: String? = null,
  val make: String? = null,
  val model: String? = null,
  val minRating: Int? = null,
  val type: SearchKind? = null,
  val isFavorite: Boolean? = null,
  /** With [isFavorite]: also those members share with the viewer, in the one space where [spaceId] says so. */
  val withSharedFavorites: Boolean? = null,
  val isInAlbum: Boolean? = null,
  val isNotInAlbum: Boolean? = null,
  /** Only a server with `unidentifiedPeople` reads it. */
  val hasUnidentifiedPeople: Boolean? = null,
  val visibility: SearchVisibility? = null,
  val ocr: String? = null,
  val description: String? = null,
  val originalFileName: String? = null,
  /** Epoch milliseconds. */
  val takenAfter: Long? = null,
  val takenBefore: Long? = null,
  val ownerId: String? = null,
  val albumId: String? = null,
  val spaceId: String? = null,
  val withSharedSpaces: Boolean? = null,
  val withPartners: Boolean? = null,
  /** Only the Photos scope sets it, and only while browsing. */
  val libraryView: LibraryView? = null,
  val query: String? = null,
  val queryAssetId: String? = null,
) {
  /** Archived only: archive visibility. Shared spaces, the favorites shared in them and partners only exist on the timeline, so they go. */
  fun archivedOnly(): SearchParams =
    copy(visibility = SearchVisibility.Archive, withSharedSpaces = null, withSharedFavorites = null, withPartners = null, libraryView = null)

  /**
   * What a stock Immich server knows. The fork's parameters would be dropped there or widen nothing, so they never leave the app
   * (`upstreamOnlyParams`). Tokens of people (`person:…`) are the fork's too.
   */
  fun upstreamOnly(): SearchParams = SearchParams(
    personIds = personIds?.filter { ':' !in it }, tagIds = tagIds, untagged = untagged, country = country, state = state, city = city,
    make = make, model = model, minRating = minRating, type = type, isFavorite = isFavorite, isNotInAlbum = isNotInAlbum,
    visibility = visibility, ocr = ocr, description = description, originalFileName = originalFileName, takenAfter = takenAfter,
    takenBefore = takenBefore, albumId = albumId, query = query, queryAssetId = queryAssetId,
  )

  companion object {
    private val iso = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

    /** As Dart's `toUtc().toIso8601String()`. */
    fun instant(millis: Long): String = iso.format(Instant.ofEpochMilli(millis))
  }
}

/** `personal` or `spaces`; Both is no view. */
val LibraryView.wire: String? get() = when (this) {
  LibraryView.Both -> null
  LibraryView.Personal -> "personal"
  LibraryView.Spaces -> "spaces"
}
