package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.CollectionLists
import de.opennoodle.gallery.core.api.CollectionTopics
import de.opennoodle.gallery.core.api.NamesakeScope
import de.opennoodle.gallery.core.api.PeopleCollection
import de.opennoodle.gallery.core.api.PeopleFilter
import de.opennoodle.gallery.core.api.PeopleList
import de.opennoodle.gallery.core.api.PeopleQuery
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonDetails
import de.opennoodle.gallery.core.api.PersonEdit
import de.opennoodle.gallery.core.api.PersonPhotos
import de.opennoodle.gallery.core.api.PersonFaces
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.api.ServerListState
import de.opennoodle.gallery.core.api.ServerLists
import de.opennoodle.gallery.core.api.ServerPerson
import de.opennoodle.gallery.core.api.SyncStatusPort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.UserPreferences
import de.opennoodle.gallery.core.api.peopleList
import de.opennoodle.gallery.core.db.DatabaseCollections
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** People: the server's lists, with what was synced where [peopleList] says so, and what was edited before they are read again. */
@OptIn(ExperimentalCoroutinesApi::class)
class People internal constructor(
  scope: CoroutineScope,
  private val account: Flow<AccountKey?>,
  private val read: DatabaseCollections,
  private val lists: CollectionLists,
  private val registry: ServerLists,
  sync: SyncStatusPort,
  private val peopleOn: suspend (RemoteId, RemoteId?) -> List<Person>,
  private val facesOf: suspend (PersonRef, Int) -> PersonFaces,
  private val namesakeOf: suspend (PersonRef, String, NamesakeScope) -> Person?,
) : PeopleCollection {
  private val edits = MutableStateFlow<Map<PersonRef, PersonEdit>>(emptyMap())

  /** Who is gone, and whom they became. What was synced, or said before, still has them. */
  override val merges = MutableStateFlow<Map<PersonRef, PersonRef>>(emptyMap())

  /** For a sign-out hook: an edit of one account's is not shown on the next one's person of the same id, even for a moment. */
  fun forget() {
    edits.value = emptyMap()
    merges.value = emptyMap()
  }
  private val minimumFaces: Flow<Int> = sync.preferences.map { (it ?: UserPreferences()).minimumFaces }.distinctUntilChanged()

  init {
    scope.launch {
      // Nothing of one account's outlives it.
      account.distinctUntilChanged().drop(1).collect { forget() }
    }
    scope.launch {
      // Their server lists are not synced, but what is synced says when they may have changed. Once per stream: a first sync writes
      // faces for minutes.
      var seen = read.peopleChangedSince(null).first
      sync.status.map { it.completedAt }.distinctUntilChanged().drop(1).collect {
        val (now, changed) = read.peopleChangedSince(seen)
        seen = now
        if (changed) registry.invalidate(CollectionTopics.PEOPLE)
      }
    }
  }

  internal fun edited(person: PersonRef, edit: PersonEdit) = edits.update { it + (person to (it[person]?.then(edit) ?: edit)) }

  internal fun merged(person: PersonRef, into: PersonRef) {
    edits.update { it - person }
    merges.update { it + (person to into) - into }
  }

  /** Whom they are now, after every merge since. */
  private fun survivor(ref: PersonRef): PersonRef {
    var now = ref
    while (true) now = merges.value[now]?.takeIf { it != ref } ?: return now
  }

  override suspend fun namesake(ref: PersonRef, name: String, scope: NamesakeScope): Person? = if (name.isBlank()) null else namesakeOf(ref, name, scope)

  override fun again() = registry.invalidate(CollectionTopics.PEOPLE)

  override fun list(query: PeopleQuery, space: RemoteId?): Flow<PeopleList> {
    val server = lists.people(space, query.filter).state
    // Only where it may be shown: reading all faces is work. A space's people are there where the server syncs them.
    val own = combine(account, server.map { it.value == null }.distinctUntilChanged(), ::Pair).distinctUntilChanged().flatMapLatest { (account, isNeeded) ->
      if (account == null || !isNeeded) flowOf(null)
      else minimumFaces.flatMapLatest { if (space == null) read.people(account, it) else read.spacePeople(account, space, it) }
    }
    val everybody = lists.people(space).state
    return combine(server, own, edits, merges) { said, mine, edits, merges ->
      // What is known of it, and not a reason to read it.
      peopleList(space, query, said, everybody.value.takeIf { query.filter != PeopleFilter.All }, mine, edits).without(merges.keys)
    }
  }

  private fun PeopleList.without(gone: Set<PersonRef>) =
    if (people.none { it.ref in gone }) this else PeopleList(people.filter { it.ref !in gone }, origin, readAt, isRefreshing, error)

  override fun person(ref: PersonRef): Flow<PersonDetails> = if (ref.space != null) ofSpace(ref, ref.space!!) else {
    account.flatMapLatest { account ->
      if (account == null) flowOf(PersonDetails(error = AppError.Unauthorized))
      else read.person(account, ref.id).flatMapLatest { own ->
        // A link may be about somebody of a space, which only the server's list knows.
        if (own != null) flowOf(PersonDetails(own.copy(photos = listed(ref)?.second?.photos)))
        else combine(lists.people(null).state, edits) { said, edits -> linked(ref, said, edits) }
      }
    }
  }

  private fun linked(ref: PersonRef, said: ServerListState<List<ServerPerson>>, edits: Map<PersonRef, PersonEdit>): PersonDetails {
    val person = said.value?.firstOrNull { it.id == ref.id }?.toPerson()
    return when {
      person != null -> PersonDetails(person.with(edits, said.readAt))
      said.isRefreshing -> PersonDetails()
      said.error != null -> PersonDetails(error = said.error)
      said.value != null -> PersonDetails(error = AppError.Gone)
      else -> PersonDetails()
    }
  }

  private fun ofSpace(ref: PersonRef, space: RemoteId): Flow<PersonDetails> = combine(lists.person(space, ref.id).state, edits) { said, edits ->
    val isGone = said.error == AppError.Gone || said.error == AppError.Forbidden || said.error == AppError.Unsupported
    // Where they were opened from they are known already.
    val (readAt, person) = if (isGone) null to null else said.value?.let { said.readAt to it.toPerson() } ?: listed(ref) ?: (null to null)
    PersonDetails(person?.with(edits, readAt), said.error.takeIf { person != null || !said.isRefreshing })
  }

  private fun Person.with(edits: Map<PersonRef, PersonEdit>, readAt: Long?): Person =
    edits[ref]?.takeIf { readAt == null || it.at >= readAt }?.on(this) ?: this

  /** As a list that was read says and when, without reading one. */
  private fun listed(ref: PersonRef): Pair<Long?, Person>? {
    for (space in listOf(ref.space, null).distinct()) for (filter in PeopleFilter.entries) {
      val said = lists.people(space, filter).state.value
      said.value?.firstOrNull { it.id == ref.id && it.space == ref.space }?.let { return said.readAt to it.toPerson() }
    }
    return null
  }

  override fun photos(ref: PersonRef): Flow<PersonPhotos> {
    val space = ref.space ?: return flowOf(PersonPhotos(TimelineScope.Person(ref.id)))
    // Their faces are not synced, but the photos of the space are: the server says which.
    return lists.photosOf(space, ref.id).state.map { said ->
      PersonPhotos(said.value?.let(TimelineScope::RemoteAssets), said.error.takeIf { said.value != null || !said.isRefreshing })
    }
  }

  override suspend fun faces(ref: PersonRef, page: Int): PersonFaces = facesOf(ref, page)

  override suspend fun on(asset: RemoteId, owner: RemoteId?): List<Person> = peopleOn(asset, owner).mapNotNull { person ->
    val ref = survivor(person.ref)
    if (ref == person.ref) person else person(ref).first { !it.isLoading }.person
  }.distinctBy { it.ref }
}
