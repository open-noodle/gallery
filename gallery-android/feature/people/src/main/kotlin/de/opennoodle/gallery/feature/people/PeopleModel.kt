package de.opennoodle.gallery.feature.people

import androidx.compose.runtime.Immutable
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.CollectionContext
import de.opennoodle.gallery.core.api.CollectionResult
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.NamesakeScope
import de.opennoodle.gallery.core.api.PeopleFilter
import de.opennoodle.gallery.core.api.PeopleList
import de.opennoodle.gallery.core.api.PeopleOrigin
import de.opennoodle.gallery.core.api.PeopleQuery
import de.opennoodle.gallery.core.api.PeopleSort
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonDetails
import de.opennoodle.gallery.core.api.PersonFaces
import de.opennoodle.gallery.core.api.PersonOperation
import de.opennoodle.gallery.core.api.PersonPhotos
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.api.SpaceOperation
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.api.personAccess
import de.opennoodle.gallery.core.api.spaceAccess
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.collections.CardDensity
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import java.time.LocalDate

/** Who may edit whom, as far as it is known. Until a space is, the server decides; in the [only] space nobody may before. */
@Immutable
class EditRules(private val context: CollectionContext, private val spaces: Map<RemoteId, Space> = emptyMap(), private val only: RemoteId? = null) {
  val isOnline: Boolean get() = context.isOnline
  val hasSpaces: Boolean get() = Capability.SharedSpaces in context.capabilities

  /** The space whose page it is, null on everybody's. */
  val space: RemoteId? get() = only

  fun access(operation: PersonOperation, person: PersonRef): CollectionAccess =
    if (only != null) spaces[only].let { spaceAccess(SpaceOperation.EditPeople, it?.role, context, hasPeople = it?.hasPeople ?: true) }
    else personAccess(operation, person, person.space?.let(spaces::get), context)
}

@Immutable
class PeopleState(
  val list: PeopleList = PeopleList(),
  val query: PeopleQuery = PeopleQuery(),
  val rules: EditRules = EditRules(CollectionContext(null)),
  /** How big the faces are, as last pinched or chosen. */
  val density: CardDensity = CardDensity.Medium,
  /** The server lists a pet that [list] does not have. */
  otherPets: Boolean = false,
) {
  /** Only a Gallery server knows pets, and people and pets are told apart only while there is a pet or a choice to undo, as in search. */
  val canFilter: Boolean = rules.hasSpaces && (query.filter != PeopleFilter.All || otherPets || list.people.any { it.isPet })

  /** The server was asked for something the app has to show without it. */
  val isStale: Boolean get() = list.origin != PeopleOrigin.Nowhere && list.error != null
}

/** Changes of people, whichever screen asks. They go on when it is left. */
class PeopleEdits(private val collections: CollectionsPort, private val among: NamesakeScope = NamesakeScope.Everybody) {
  /** Whom the name already belongs to, among those of the page. */
  suspend fun namesake(person: PersonRef, name: String): Person? = collections.people.namesake(person, name, among)
  suspend fun merge(person: PersonRef, into: PersonRef, isConfirmed: Boolean): CollectionResult =
    collections.start(CollectionChange.MergePerson(person, into, isConfirmed)).await()

  /** Null when the server did it. */
  suspend fun name(person: PersonRef, name: String): AppError? = collections.start(CollectionChange.EditPerson(person, name = name)).await().error
  suspend fun faces(person: PersonRef, page: Int): PersonFaces = collections.people.faces(person, page)

  /** One of their faces becomes their picture, drawn everywhere at once from [faces]. */
  suspend fun picture(person: PersonRef, face: RemoteId, faces: FacePictures): AppError? {
    val result = collections.start(CollectionChange.SetPersonPicture(person, face)).await()
    if (result.error == null) faces.choose(person, face, result.version)
    return result.error
  }

  suspend fun birthday(person: PersonRef, day: LocalDate): AppError? = collections.start(CollectionChange.EditPerson(person, birthDate = day)).await().error
}

/**
 * A page of people: everybody, or with [space] those of it. Asks for nothing while nobody collects [state]. [fixed] is for a shelf
 * of them, which the choices of the page do not change.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PeopleModel(
  scope: CoroutineScope,
  private val collections: CollectionsPort,
  private val settings: AppSettingsPort,
  context: Flow<CollectionContext>,
  val space: RemoteId? = null,
  private val fixed: PeopleQuery? = null,
) {
  val edits = PeopleEdits(collections, space?.let(NamesakeScope::Space) ?: NamesakeScope.Everybody)

  private val query: Flow<PeopleQuery> = combine(settings.state, context) { chosen, context ->
    if (fixed != null) return@combine fixed
    // What was chosen on another server must not reach one that has no pets.
    PeopleQuery(chosen.peopleSort, if (Capability.SharedSpaces in context.capabilities) chosen.peopleFilter else PeopleFilter.All)
  }.distinctUntilChanged()

  private val list: Flow<Pair<PeopleQuery, PeopleList>> = query.flatMapLatest { query -> collections.people.list(query, space).map { query to it } }
    .shareIn(scope, SharingStarted.WhileSubscribed(), replay = 1)

  /** Their roles are read only where somebody is of a space. */
  private val spaces: Flow<List<Space>> = list.map { (_, list) -> space != null || list.people.any { it.ref.space != null } }
    .distinctUntilChanged().flatMapLatest { if (it) collections.spaces else flowOf(emptyList()) }.onStart { emit(emptyList()) }

  /**
   * The list of everybody leaves out a pet without a name on few photos, which the pets' own list has. That one is asked for only where
   * the first shows no pet: otherwise nothing would lead to them.
   */
  private val otherPets: Flow<Boolean> = combine(list, context) { (query, list), context ->
    fixed == null && Capability.SharedSpaces in context.capabilities && query.filter == PeopleFilter.All &&
      list.origin == PeopleOrigin.Server && list.people.none { it.isPet }
  }.distinctUntilChanged().flatMapLatest { isAsked ->
    // An older server answers with everybody, so they are looked at.
    if (isAsked) collections.people.list(PeopleQuery(filter = PeopleFilter.Pets), space).map { pets -> pets.people.any { it.isPet } }.onStart { emit(false) }
    else flowOf(false)
  }.distinctUntilChanged()

  private val density = settings.state.map { it.cards.people }.distinctUntilChanged()

  val state: StateFlow<PeopleState> = combine(list, spaces, context, density, otherPets) { (query, list), spaces, context, density, otherPets ->
    PeopleState(list, query, EditRules(context, spaces.associateBy { it.id }, space), density, otherPets)
  }.stateIn(scope, SharingStarted.WhileSubscribed(KEPT_MS), PeopleState())

  fun sort(by: PeopleSort) = settings.change { it.copy(peopleSort = by) }
  fun filter(by: PeopleFilter) = settings.change { it.copy(peopleFilter = by) }

  /** Pinched, or chosen in the sort sheet. */
  fun density(to: CardDensity) = settings.change { it.copy(cards = it.cards.copy(people = to)) }

  /** Again, for what could not be read. */
  fun retry() = collections.people.again()
}

@Immutable
class PersonState(
  val details: PersonDetails = PersonDetails(),
  val photos: PhotosState = PhotosState.Loading,
  val rules: EditRules = EditRules(CollectionContext(null)),
) {
  val person: Person? get() = details.person

  fun access(operation: PersonOperation): CollectionAccess = person?.let { rules.access(operation, it.ref) } ?: CollectionAccess.Hidden
}

sealed interface PhotosState {
  data object Loading : PhotosState

  /**
   * [list] is the same while it is the same photos that are shown, however many come or go. [scope] is where they are listed, [source]
   * what lists them.
   */
  class Photos(val snapshot: IndexSnapshot, val list: Any, val scope: TimelineScope? = null, val source: TimelineSource? = null) : PhotosState

  data object Empty : PhotosState

  /** Null: it could not be read here. */
  class Missing(val error: AppError?) : PhotosState
}

/** Somebody's page. A link does not say whose profile it is about; the page then is that of the right one. */
@OptIn(ExperimentalCoroutinesApi::class)
class PersonModel(
  scope: CoroutineScope,
  private val collections: CollectionsPort,
  private val timelines: TimelinePort,
  context: Flow<CollectionContext>,
  val ref: PersonRef,
  /** Among whom a typed name is looked for: the space's people where the page was opened in the space, as on the web. */
  namesakes: NamesakeScope = NamesakeScope.Everybody,
) {
  val edits = PeopleEdits(collections, namesakes)
  private val source = MutableStateFlow<TimelineSource?>(null)
  private val details = collections.people.person(ref).shareIn(scope, SharingStarted.WhileSubscribed(), replay = 1)

  private val photos: Flow<PhotosState> = details.map { it.person?.ref }.distinctUntilChanged().flatMapLatest { person ->
    if (person == null) flowOf(PhotosState.Loading) else shown(person)
  }

  private fun shown(person: PersonRef): Flow<PhotosState> = collections.people.photos(person).distinctUntilChanged { a, b ->
    a.scope == b.scope && (a.scope != null || a.error == b.error)
  }.flatMapLatest { photos: PersonPhotos ->
    val scope = photos.scope ?: return@flatMapLatest flowOf(if (photos.error == null) PhotosState.Loading else PhotosState.Missing(photos.error))
    flow {
      val opened = timelines.open(scope) ?: return@flow emit(PhotosState.Missing(null))
      source.value = opened
      try {
        emitAll(opened.state.map { state(it, person, scope, opened) })
        awaitCancellation()
      } finally {
        source.compareAndSet(opened, null)
        opened.close()
      }
    }
  }

  private fun state(timeline: TimelineState, person: PersonRef, scope: TimelineScope, source: TimelineSource): PhotosState = when (timeline) {
    TimelineState.Loading -> PhotosState.Loading
    is TimelineState.Failed -> PhotosState.Missing(null)
    is TimelineState.Ready -> if (timeline.snapshot.size == 0) PhotosState.Empty else PhotosState.Photos(timeline.snapshot, person, scope, source)
  }

  private val spaces: Flow<List<Space>> = details.map { it.person?.ref?.space }.distinctUntilChanged()
    .flatMapLatest { if (it == null) flowOf(emptyList()) else collections.spaces }.onStart { emit(emptyList()) }

  val state: StateFlow<PersonState> = combine(details, photos, spaces, context) { details, photos, spaces, context ->
    PersonState(details, photos, EditRules(context, spaces.associateBy { it.id }))
  }.stateIn(scope, SharingStarted.WhileSubscribed(KEPT_MS), PersonState())

  suspend fun photoDetails(rows: List<RowKey>): List<AssetDetails> = source.value?.details(rows).orEmpty()

  fun retry() {
    source.value?.refresh()
    collections.people.again()
  }
}

/** A window that turns finds its page as it was. */
private const val KEPT_MS = 5_000L
