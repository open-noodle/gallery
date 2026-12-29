package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.Period
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

// People and pets. Faces are synced of the viewer's own photos only, so everybody else is the server's to name: a person has either
// a row here, or a profile in a space. The two have ids and endpoints of their own, and must not be confused.

/** Whose profile: the viewer's own, or with [space] that space's, which that space names, draws and lets its editors change. */
@Serializable
data class PersonRef(val id: RemoteId, val space: RemoteId? = null) {
  /** As the server's search and its filters name them, outside of a space. Within one they take the plain [id]. */
  val filterId: String get() = (if (space == null) "person:" else "space-person:") + id
}

/** Whose profile a suggestion of the search is: its [primary], or else what its [filterId] says. Null when that says nothing. */
fun suggestedPerson(filterId: String, primary: PersonRef?): PersonRef? =
  primary ?: RemoteId.parse(filterId.removePrefix("person:"))?.let { PersonRef(it) }

data class Person(
  val ref: PersonRef,
  val name: String,
  val birthDate: LocalDate? = null,
  /** Of the picture of their face. */
  val updatedAt: Long? = null,
  /** Null where nobody has counted. */
  val photos: Int? = null,
  val isFavorite: Boolean = false,
  val isPet: Boolean = false,
) {
  /** Spaces are no name. */
  val hasName: Boolean get() = name.isNotBlank()
}

@Serializable
enum class PeopleSort { PhotoCount, Name }

@Serializable
enum class PeopleFilter { All, People, Pets }

data class PeopleQuery(val sort: PeopleSort = PeopleSort.PhotoCount, val filter: PeopleFilter = PeopleFilter.All)

/**
 * Favorites first, then those with a name, then as [sort] says: `comparePeople` of people_sort.dart and of the web. Total, so that a
 * list keeps its order.
 */
fun comparePeople(sort: PeopleSort): Comparator<Person> {
  val name = compareBy<Person> { it.name.trim().lowercase() }
  val photos = compareByDescending<Person> { it.photos ?: 0 }
  val tiers = compareByDescending<Person> { it.isFavorite }.thenByDescending { it.hasName }
  // Those without a name have one and the same, so by name too their photos order them.
  val said = if (sort == PeopleSort.Name) name.then(photos) else photos.then(name)
  return tiers.then(said).thenComparator { a, b -> compareIds(a.ref.id, b.ref.id) }
}

/** As their texts compare. */
private fun compareIds(a: RemoteId, b: RemoteId): Int =
  java.lang.Long.compareUnsigned(a.high, b.high).let { if (it != 0) it else java.lang.Long.compareUnsigned(a.low, b.low) }

/** Among whom somebody with the typed name is looked for, as on the web. */
sealed interface NamesakeScope {
  /** Everybody the viewer sees: the People page and what it leads to. */
  data object Everybody : NamesakeScope
  data class Space(val space: RemoteId) : NamesakeScope
}

/** Why two people were not merged. */
enum class MergeRefusal {
  /** It would merge people of somebody else as well, which the administrator allows only when it is said again. */
  NeedsConfirmation,

  /** The same, where the administrator does not allow it. */
  AcrossOwners,
  NotAccessible,

  /** Something changed the same people at the same time. */
  Conflict,
  Other,
}

/** How old somebody is, in the steps they are said in. */
sealed interface Age {
  data class Months(val months: Int) : Age

  /** One year, and [months] more. */
  data class YearAndMonths(val months: Int) : Age
  data class Years(val years: Int) : Age
}

/** Null for a birthday that is still to come. */
fun ageAt(birth: LocalDate, day: LocalDate): Age? {
  if (day < birth) return null
  val months = Period.between(birth, day).toTotalMonths().toInt()
  return when {
    months < 12 -> Age.Months(months)
    months in 13..23 -> Age.YearAndMonths(months - 12)
    else -> Age.Years(months / 12)
  }
}

/** Where a list of people is from. */
enum class PeopleOrigin {
  /** There is none yet. */
  Nowhere,

  /** The server's, as it was last. */
  Server,

  /** The viewer's own, as they were synced: those of spaces are missing, and pets cannot be told apart. */
  Device,
}

class PeopleList(
  val people: List<Person> = emptyList(),
  val origin: PeopleOrigin = PeopleOrigin.Nowhere,
  /** When the server said so. */
  val readAt: Long? = null,
  val isRefreshing: Boolean = false,
  /** Why it could not be read anew. */
  val error: AppError? = null,
) {
  /** There is nothing to show instead. */
  val isMissing: Boolean get() = origin == PeopleOrigin.Nowhere && error != null && !isRefreshing
}

/**
 * What a page of people shows. [server] is the list that was asked for, [everybody] the unfiltered one, [own] what was synced, or
 * null while that is not read: the viewer's own people, or with a [space] that space's people, where the server syncs them.
 *
 * What the server said last counts, however old. Before it ever did, what was synced is better than nothing, but not under a
 * filter: the viewer's own cannot be told from pets here, and a space's are not told from the kinds of animal that are no pets.
 * Only when the server cannot be asked they are shown all the same, because an empty page would look like a loss; a space's
 * are then told apart by what they are.
 */
fun peopleList(
  space: RemoteId?,
  query: PeopleQuery,
  server: ServerListState<List<ServerPerson>>,
  everybody: ServerListState<List<ServerPerson>>?,
  own: List<Person>?,
  edits: Map<PersonRef, PersonEdit> = emptyMap(),
): PeopleList {
  fun said(people: List<ServerPerson>) = people.map { it.toPerson() }
  fun list(people: List<Person>, origin: PeopleOrigin, readAt: Long? = null) = PeopleList(
    people.map { person -> edits[person.ref]?.takeIf { readAt == null || it.at >= readAt }?.on(person) ?: person }.sortedWith(comparePeople(query.sort)),
    origin, readAt, server.isRefreshing, server.error,
  )
  server.value?.let { return list(said(it), PeopleOrigin.Server, server.readAt) }
  val nothing = PeopleList(isRefreshing = server.isRefreshing, error = server.error)
  if (query.filter == PeopleFilter.All) {
    return if (own != null && (own.isNotEmpty() || server.error != null)) list(own, PeopleOrigin.Device) else nothing
  }
  if (server.error == null) return nothing
  val pets = query.filter == PeopleFilter.Pets
  val known = everybody?.value?.let(::said)?.filter { it.isPet == pets }
  return when {
    !known.isNullOrEmpty() -> list(known, PeopleOrigin.Server, everybody.readAt)
    own != null -> list(if (space != null) own.filter { it.isPet == pets } else own, PeopleOrigin.Device)
    else -> nothing
  }
}

/** What the server confirmed at [at], until a list says it itself. */
data class PersonEdit(val at: Long, val name: String? = null, val birthDate: LocalDate? = null) {
  fun on(person: Person) = person.copy(name = name ?: person.name, birthDate = birthDate ?: person.birthDate)

  fun then(later: PersonEdit) = PersonEdit(later.at, later.name ?: name, later.birthDate ?: birthDate)
}

/** [person] as far as it is known. */
class PersonDetails(
  val person: Person? = null,
  /** There is nobody to show, and why: gone or not for this viewer, or the server cannot be asked. */
  val error: AppError? = null,
) {
  val isLoading: Boolean get() = person == null && error == null
}

/** Which photos somebody is on. */
class PersonPhotos(
  /** Null while it is not known. */
  val scope: TimelineScope? = null,
  /** Why it cannot be, or cannot be read anew. */
  val error: AppError? = null,
)

/** One face of somebody, on one photo. [isPicture]: it is their picture now. */
data class PersonFace(val id: RemoteId, val takenOn: LocalDate? = null, val isPicture: Boolean = false)

/** A page of them, or why it could not be read. */
class PersonFaces(val faces: List<PersonFace> = emptyList(), val hasMore: Boolean = false, val error: AppError? = null)

private val NoMerges = MutableStateFlow<Map<PersonRef, PersonRef>>(emptyMap())

/**
 * People, as a part of [CollectionsPort]. Changing one is [CollectionChange.EditPerson], [CollectionChange.SetPersonPicture] or
 * [CollectionChange.MergePerson].
 */
interface PeopleCollection {
  /** Everybody the viewer sees, or with a [space] its people. Hidden ones are in no list. */
  fun list(query: PeopleQuery, space: RemoteId? = null): Flow<PeopleList>

  /** [ref] may be the link's, which does not say whose profile it is: then the person has the right one. */
  fun person(ref: PersonRef): Flow<PersonDetails>

  fun photos(ref: PersonRef): Flow<PersonPhotos>

  /** Who is on a photo: from what was synced for the viewer's own, from the server for others, and nobody where it cannot be asked. */
  suspend fun on(asset: RemoteId, owner: RemoteId?): List<Person>

  /** The faces found of them, a page at a time from 1, for choosing their picture: the web's list. Only the server knows them. */
  suspend fun faces(ref: PersonRef, page: Int): PersonFaces = PersonFaces(error = AppError.Unsupported)

  /** Who is gone, and whom they became, since the app started: whatever leads to the one must lead to the other. */
  val merges: StateFlow<Map<PersonRef, PersonRef>> get() = NoMerges

  /**
   * Somebody other than [ref] who has the [name] already, hidden ones among them where the web looks for those too. Null also where
   * that cannot be asked: the name is saved then, as on the web.
   */
  suspend fun namesake(ref: PersonRef, name: String, scope: NamesakeScope): Person? = null

  /** The user came back to where they are listed: they are read again when somebody looks. */
  fun again()
}
