package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.core.api.LibraryView
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** A section a screen fixes: neither a chip nor a part of the filters. */
enum class Section { People, When, Places, Tags, Favorites, MediaType, Rating, Camera, Albums, Text, Archived, Untagged }

/**
 * What a screen holds, and what its search can never leave (`search_scope.dart`, one case per row of the scope table of
 * `specs/2026-10-23-mobile-search-redesign-design.md`). Never a removable chip. The server's rules: `withSharedSpaces` and
 * `withPartners` belong to the scope, never to an album or a space; a space's people are bare ids in `spacePersonIds`; a personal
 * person is a bare `personIds` without `withSharedSpaces`, which would widen it to every face of that identity.
 */
@Serializable
sealed interface SearchScope {
  /** The screen's name, for the field's hint. Not part of its identity. */
  val name: String? get() = null
  val fixed: Set<Section> get() = emptySet()
  /** Favorites members share are offered in Photos and in a space, as on the web. */
  val offersSharedFavorites: Boolean get() = this is Photos || this is Space
  /** People go out as `spacePersonIds`. */
  val usesSpacePeople: Boolean get() = false
  /** The person a person's page holds: picked, and not to be taken away. */
  fun fixedPerson(): PersonPick? = null
  fun base(query: Boolean, capabilities: SearchCapabilities): SearchParams
  /** Newest and Oldest go by upload. */
  val byUpload: Boolean get() = false

  /** Own, timeline partners and the spaces on the timeline. A text or similar search spans every photo, so it ignores the view. */
  @Serializable
  data class Photos(val view: LibraryView = LibraryView.Both) : SearchScope {
    override fun base(query: Boolean, capabilities: SearchCapabilities) = SearchParams(
      visibility = SearchVisibility.Timeline, withSharedSpaces = true, withPartners = if (query) null else true,
      libraryView = if (!query && view != LibraryView.Both) view else null,
    )
  }

  @Serializable
  data class Album(val album: String, override val name: String? = null) : SearchScope {
    override val fixed get() = setOf(Section.Albums)
    override fun base(query: Boolean, capabilities: SearchCapabilities) = SearchParams(albumId = album)
  }

  /** The album alone, never its space too. Archived photos linked into it stay, as the page shows them. */
  @Serializable
  data class SpaceAlbum(val album: String, override val name: String? = null) : SearchScope {
    override val fixed get() = setOf(Section.Albums)
    override fun base(query: Boolean, capabilities: SearchCapabilities) = SearchParams(albumId = album)
  }

  @Serializable
  data class Space(val space: String, override val name: String? = null) : SearchScope {
    override val usesSpacePeople get() = true
    override fun base(query: Boolean, capabilities: SearchCapabilities) = SearchParams(spaceId = space)
  }

  @Serializable
  data class PersonalPerson(val person: String, override val name: String? = null) : SearchScope {
    override fun fixedPerson() = PersonPick(person, name.orEmpty(), person, "user-person")
    override fun base(query: Boolean, capabilities: SearchCapabilities) = SearchParams(personIds = listOf(person))
  }

  @Serializable
  data class SpacePerson(val space: String, val person: String, override val name: String? = null) : SearchScope {
    override val usesSpacePeople get() = true
    override fun fixedPerson() = PersonPick(person, name.orEmpty(), person, "space-person", space)
    override fun base(query: Boolean, capabilities: SearchCapabilities) = SearchParams(spaceId = space, spacePersonIds = listOf(person))
  }

  /** That city, within Photos. */
  @Serializable
  data class Place(val city: String) : SearchScope {
    override val name get() = city
    override val fixed get() = setOf(Section.Places)
    override fun base(query: Boolean, capabilities: SearchCapabilities) = Photos().base(query, capabilities).copy(city = city)
  }

  /**
   * What the page shows, as on the web: my photos with that tag or one under it, archived ones too, and those of the spaces on my
   * timeline. [ids] are the tag's at each person who has the path, my own first. Browsing finds any of them; a text search would want
   * all of them on one photo, so it takes my own. A server up to 6.0.0 refuses spaces with visibility unset.
   */
  @Serializable
  data class Tag(val path: String, val ids: List<String>) : SearchScope {
    override val name get() = path
    override val fixed get() = setOf(Section.Tags, Section.Untagged)
    override fun base(query: Boolean, capabilities: SearchCapabilities) = SearchParams(
      tagIds = if (query) ids.take(1) else ids, withSharedSpaces = true, visibility = if (capabilities.archiveAcrossSpaces) null else SearchVisibility.Timeline,
    )
  }

  /**
   * What the page shows: my favorites, timeline and archive, and with `searchFavoritesAcrossSpaces` also among what partners and
   * spaces share. A server without it refuses partners or spaces with visibility unset, so it gets my own alone.
   */
  @Serializable
  data object Favorites : SearchScope {
    override val fixed get() = setOf(Section.Favorites)
    override fun base(query: Boolean, capabilities: SearchCapabilities) = if (capabilities.favoritesAcrossSpaces) {
      SearchParams(isFavorite = true, withSharedSpaces = true, withPartners = if (query) null else true)
    } else {
      SearchParams(isFavorite = true)
    }
  }

  /** My archived photos. [owner] is the signed-in user. */
  @Serializable
  data class Archive(val owner: String) : SearchScope {
    override val fixed get() = setOf(Section.Archived)
    override fun base(query: Boolean, capabilities: SearchCapabilities) = SearchParams(visibility = SearchVisibility.Archive, ownerId = owner)
  }

  @Serializable
  data object Videos : SearchScope {
    override val fixed get() = setOf(Section.MediaType)
    override fun base(query: Boolean, capabilities: SearchCapabilities) = Photos().base(query, capabilities).copy(type = SearchKind.Video)
  }

  /** My own photos, timeline and archive, by upload. */
  @Serializable
  data class RecentlyAdded(val owner: String) : SearchScope {
    override val byUpload get() = true
    override fun base(query: Boolean, capabilities: SearchCapabilities) = SearchParams(ownerId = owner)
  }

  @Serializable
  data class RecentlyTaken(val owner: String) : SearchScope {
    override fun base(query: Boolean, capabilities: SearchCapabilities) = SearchParams(visibility = SearchVisibility.Timeline, ownerId = owner)
  }
}

/**
 * How taken dates go out (`SearchDateEncoding`): a server with `localTakenRange` compares wall clocks with an end that is not
 * included, so it gets midnight UTC of the first day and of the day after the last. Any other compares instants with an end that
 * is, so it gets the start of the first day and the end of the last, here.
 */
internal fun encode(range: DayRange, localTakenRange: Boolean, zone: ZoneId): Pair<Long?, Long?> = if (localTakenRange) {
  range.first?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli() to range.last?.plusDays(1)?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli()
} else {
  range.first?.atStartOfDay(zone)?.toInstant()?.toEpochMilli() to range.last?.plusDays(1)?.atStartOfDay(zone)?.toInstant()?.toEpochMilli()?.minus(1)
}

/** Scope and state: the parameters of one request in the state's mode. A filter the scope fixes is left out, so the scope wins. */
fun paramsOf(scope: SearchScope, state: SearchState, capabilities: SearchCapabilities, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): SearchParams {
  val query = state.isQueryMode
  val base = scope.base(query, capabilities)
  val filters = state.filters
  fun open(section: Section) = section !in scope.fixed

  val picked = filters.people.map { it.filterId }
  val own = if (scope.usesSpacePeople) base.spacePersonIds else base.personIds
  val people = own.orEmpty() + picked.filter { own?.contains(it) != true }
  val place = if (open(Section.Places)) filters.place else null
  val (after, before) = filters.date?.resolve(today)?.let { encode(it, capabilities.localTakenRange, zone) } ?: (null to null)
  val text = filters.text
  fun String?.blankless() = this?.trim()?.takeIf { it.isNotEmpty() }

  val params = base.copy(
    personIds = if (!scope.usesSpacePeople && people.isNotEmpty()) people else base.personIds.takeIf { !scope.usesSpacePeople },
    spacePersonIds = if (scope.usesSpacePeople && people.isNotEmpty()) people else base.spacePersonIds,
    tagIds = if (open(Section.Tags)) filters.tags.map { it.id }.ifEmpty { null } else base.tagIds,
    untagged = open(Section.Untagged) && filters.untagged && filters.tags.isEmpty(),
    country = place?.country ?: base.country,
    state = place?.state ?: base.state,
    city = place?.city ?: base.city,
    make = filters.camera?.make,
    model = filters.camera?.model,
    minRating = filters.minRating,
    type = if (open(Section.MediaType)) filters.media.kind ?: base.type else base.type,
    isFavorite = if (open(Section.Favorites) && filters.favoritesOnly) true else base.isFavorite,
    withSharedFavorites = true.takeIf { open(Section.Favorites) && scope.offersSharedFavorites && filters.favorites == FavoritesFilter.Shared },
    isInAlbum = if (open(Section.Albums) && filters.album == AlbumFilter.InAlbum) true else null,
    isNotInAlbum = if (open(Section.Albums) && filters.album == AlbumFilter.NotInAlbum) true else null,
    ocr = text.ocr.blankless(),
    // Smart search has neither filter, so a query leaves both out of options and results alike.
    description = if (query) null else text.description.blankless(),
    originalFileName = if (query) null else text.fileName.blankless(),
    takenAfter = after,
    takenBefore = before,
    query = (state.query as? Query.Text)?.text,
    queryAssetId = (state.query as? Query.SimilarTo)?.assetId,
  )
  val shown = if (open(Section.Archived) && filters.archivedOnly) params.archivedOnly() else params
  // A server from before per-user favorites refuses partners and spaces with favorites (5.2.0 answers 400): its favorites are the
  // owner's own, so they are asked for alone.
  return if (shown.isFavorite == true && !capabilities.viewerFavorites) shown.copy(withPartners = null, withSharedSpaces = null, withSharedFavorites = null) else shown
}

private val MediaFilter.kind: SearchKind? get() = when (this) {
  MediaFilter.All -> null
  MediaFilter.Photos -> SearchKind.Image
  MediaFilter.Videos -> SearchKind.Video
}
