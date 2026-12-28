package de.opennoodle.gallery.bench.host

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import de.opennoodle.gallery.core.api.AddResult
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.AlbumDetails
import de.opennoodle.gallery.core.api.AlbumLink
import de.opennoodle.gallery.core.api.AlbumOrder
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.CollectionLists
import de.opennoodle.gallery.core.api.CollectionResult
import de.opennoodle.gallery.core.api.CollectionTarget
import de.opennoodle.gallery.core.api.CollectionUser
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.HidePreview
import de.opennoodle.gallery.core.api.Memories
import de.opennoodle.gallery.core.api.Memory
import de.opennoodle.gallery.core.api.MemoryFacts
import de.opennoodle.gallery.core.api.MemoryKind
import de.opennoodle.gallery.core.api.MemoryPage
import de.opennoodle.gallery.core.api.MemoryPhoto
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.api.Partner
import de.opennoodle.gallery.core.api.Partners
import de.opennoodle.gallery.core.api.PeopleCollection
import de.opennoodle.gallery.core.api.PeopleFilter
import de.opennoodle.gallery.core.api.PeopleList
import de.opennoodle.gallery.core.api.PeopleOrigin
import de.opennoodle.gallery.core.api.PeopleQuery
import de.opennoodle.gallery.core.api.PendingUpload
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonDetails
import de.opennoodle.gallery.core.api.PersonPhotos
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.api.RemovableSpace
import de.opennoodle.gallery.core.api.ServerList
import de.opennoodle.gallery.core.api.ServerListState
import de.opennoodle.gallery.core.api.ServerMember
import de.opennoodle.gallery.core.api.ServerMemoryPhoto
import de.opennoodle.gallery.core.api.ServerPerson
import de.opennoodle.gallery.core.api.ServerSpace
import de.opennoodle.gallery.core.api.ServerUser
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.api.SpaceActivity
import de.opennoodle.gallery.core.api.SpaceAlbums
import de.opennoodle.gallery.core.api.SpaceMember
import de.opennoodle.gallery.core.api.SpaceRemoval
import de.opennoodle.gallery.core.image.ImageError
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.image.ImageRequest
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.core.image.Images
import de.opennoodle.gallery.core.model.AlbumRole
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.core.rest.cleanup.CleanupCalendar
import de.opennoodle.gallery.core.rest.cleanup.CleanupFilters
import de.opennoodle.gallery.core.rest.cleanup.CleanupQueue
import de.opennoodle.gallery.core.rest.cleanup.CleanupServer
import de.opennoodle.gallery.core.rest.cleanup.RewindYear
import de.opennoodle.gallery.core.rest.cleanup.ResolveGroup
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import java.time.LocalDate
import java.time.ZoneOffset

/** Who the harness is signed in as: the owner of every photo of [FakeCore]. */
internal val VIEWER = RemoteId(0, 1)

/** The account's albums, spaces, people, partners and today's memories, as a server of a library this size would have them. */
class BenchCollections(private val core: FakeCore) : CollectionsPort {
  private fun user(i: Int, name: String) = CollectionUser(RemoteId(5, i.toLong()), name, "${name.lowercase()}@example.org", COLORS[i % COLORS.size], false, 0)

  private val me = CollectionUser(VIEWER, "Bench", "bench@example.org", "pink", false, 0)
  private val others = NAMES.mapIndexed { i, name -> user(i, name) }

  /** A photo of the made-up index, newest first: [at] of its positions. */
  private fun photo(at: Int): AssetDetails = core.details(listOf(RowKey(0, core.first.keyLow(at % core.first.size)))).single()

  private val albumList = (0 until 24).map { i ->
    val owner = if (i % 5 == 4) others[i % others.size] else me
    Album(
      RemoteId(7, i.toLong()), ALBUMS[i % ALBUMS.size] + " ${2026 - i / ALBUMS.size}", "", NOW - i * DAY * 9, NOW - i * DAY, photo(i * 977), i % 3 == 0,
      AlbumOrder.NewestFirst, 20 + i * 37, NOW - (i + 30) * DAY, NOW - i * DAY, owner, if (owner === me) AlbumRole.Owner else AlbumRole.Editor, i % 4 == 0 || owner !== me,
    )
  }

  private val spaceList = (0 until 6).map { i ->
    val role = SpaceRole.entries[(i + 2) % SpaceRole.entries.size]
    val members = listOf(SpaceMember(me, role, NOW - DAY * 40, true)) + others.take(2 + i % 3).map { SpaceMember(it, SpaceRole.Editor, NOW - DAY * 30, true) }
    Space(
      RemoteId(6, i.toLong()), SPACES[i], null, COLORS[i % COLORS.size], if (role == SpaceRole.Owner) VIEWER else others[i].id, if (i % 2 == 0) photo(i * 4_001) else null, null,
      true, i == 1, NOW - i * DAY, NOW - DAY * 60, NOW - i * DAY, members, 300 + i * 410, i % 3, (0 until 4).map { photo(i * 4_001 + it * 13) }, role, true,
      newPhotos = if (i % 2 == 1) 3 + i else null, lastContributor = if (i % 2 == 1) others[i].name else null,
    )
  }

  override val albums: Flow<List<Album>> = flowOf(albumList)
  override val spaces: Flow<List<Space>> = flowOf(spaceList)
  override val partners: Flow<Partners> = flowOf(Partners(listOf(Partner(others[0], true)), listOf(Partner(others[1], true))))
  override val memories: Memories = BenchMemories()
  override val people: PeopleCollection = BenchPeople()
  override val lists: CollectionLists = BenchLists()

  override fun album(id: RemoteId): Flow<AlbumDetails?> = flowOf(null)
  override suspend fun rowsOf(album: RemoteId): Set<RowKey> = emptySet()
  override suspend fun albumsWith(asset: RemoteId): List<Album> = emptyList()
  override fun space(id: RemoteId): Flow<Space?> = flowOf(spaceList.firstOrNull { it.id == id })
  override fun spaceAlbums(space: RemoteId): Flow<SpaceAlbums> = flowOf(SpaceAlbums.None)
  override suspend fun removableSpaces(assets: Collection<RemoteId>): List<RemovableSpace> = emptyList()
  override suspend fun spaceOf(asset: RemoteId): RemoteId? = null
  override fun start(change: CollectionChange): Deferred<CollectionResult> = CompletableDeferred(CollectionResult())
  override fun add(target: CollectionTarget, photos: List<AssetRef>): Deferred<AddResult> =
    CompletableDeferred(AddResult(photos.mapNotNull { it.remote }, emptyList(), emptyList(), emptyMap(), emptyList()))
  override suspend fun addToSpace(space: RemoteId, assets: List<RemoteId>) = MutationResult(assets)
  override suspend fun removeFromSpace(space: RemoteId, assets: List<RemoteId>) = SpaceRemoval(assets, 0, null)
  override suspend fun hidePreview(space: RemoteId, album: RemoteId?): HidePreview? = null
  override fun pendingUploads(target: CollectionTarget): Flow<List<PendingUpload>> = flowOf(emptyList())

  /** Everybody on the photos, those on most first, with a few pets, as the server lists them. */
  private inner class BenchPeople : PeopleCollection {
    private val everybody = (0 until 40).map { i ->
      Person(PersonRef(RemoteId(4, i.toLong())), if (i < 30) PEOPLE[i % PEOPLE.size] + if (i >= PEOPLE.size) " ${i / PEOPLE.size + 1}" else "" else "", updatedAt = 1, photos = 2_000 / (i + 1), isFavorite = i == 2, isPet = i % 13 == 12)
    }

    override fun list(query: PeopleQuery, space: RemoteId?): Flow<PeopleList> = flowOf(
      PeopleList(
        everybody.filter { query.filter == PeopleFilter.All || it.isPet == (query.filter == PeopleFilter.Pets) }.sortedByDescending { it.photos },
        PeopleOrigin.Server, NOW,
      ),
    )

    override fun person(ref: PersonRef): Flow<PersonDetails> = flowOf(PersonDetails(everybody.firstOrNull { it.ref == ref }, if (everybody.none { it.ref == ref }) AppError.Gone else null))
    override fun photos(ref: PersonRef): Flow<PersonPhotos> = flowOf(PersonPhotos(error = AppError.Gone))
    override suspend fun on(asset: RemoteId, owner: RemoteId?): List<Person> = everybody.take((asset.low % 3).toInt())
    override fun again() = Unit
  }

  /** What only the server knows: each card of the Spaces tab, read once. */
  private inner class BenchLists : CollectionLists {
    override val spaces: ServerList<List<ServerSpace>> = Listed(
      spaceList.map { space ->
        ServerSpace(
          space.id, space.name, space.createdBy, space.description, space.color, space.createdAt, space.updatedAt, space.lastActivityAt, space.photos, space.albums,
          space.recent.mapNotNull { it.ref.remote }, space.members.map { ServerMember(it.user.id, it.user.name, role = it.role?.name?.lowercase()) }, space.newPhotos,
          space.lastContributor, space.hasPeople, space.hasPets,
        )
      },
    )

    override fun space(id: RemoteId): ServerList<ServerSpace> = Listed(null)
    override fun members(space: RemoteId): ServerList<List<ServerMember>> = Listed(emptyList())
    override fun activity(space: RemoteId): ServerList<List<SpaceActivity>> = Listed(emptyList())
    override fun people(space: RemoteId?, filter: PeopleFilter): ServerList<List<ServerPerson>> = Listed(emptyList())
    override fun person(space: RemoteId, id: RemoteId): ServerList<ServerPerson> = Listed(null)
    override fun photosOf(space: RemoteId, person: RemoteId): ServerList<List<RemoteId>> = Listed(emptyList())
    override fun albumLinks(album: RemoteId): ServerList<List<AlbumLink>> = Listed(emptyList())
    override val users: ServerList<List<ServerUser>> = Listed(others.map { ServerUser(it.id, it.name, it.email, it.avatarColor) })
  }

  /** As read a moment ago; asked again, it answers the same. */
  private class Listed<T>(value: T?) : ServerList<T> {
    override val state: StateFlow<ServerListState<T>> = MutableStateFlow(if (value == null) ServerListState() else ServerListState(value, NOW))
    override suspend fun refresh(): AppError? = null
    override suspend fun loadMore(): AppError? = null
    override suspend fun patch(change: (T) -> T) = Unit
  }

  /** Today's: eight memories of twelve photos each, the photos the server's own (`/memories`). */
  private class BenchMemories : Memories {
    private val today = (0 until 8).map { k ->
      Memory(
        RemoteId(8, k.toLong()), MemoryFacts(MemoryKind.OnThisDay, 2015 + k), k == 2, LocalDate.of(2015 + k, 12, 10).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        List(12) { i ->
          val n = k * 100 + i
          MemoryPhoto(ServerMemoryPhoto(RemoteId(9, n.toLong()), VIEWER, name = "$n.jpg", width = 1440, height = 1080, thumbHash = "1QcSHQRnh493V4dIh4eXh1h4kJUI").details())
        },
      )
    }

    override val isOn: Flow<Boolean> = flowOf(true)
    override val lane: Flow<List<Memory>?> = flowOf(today)
    override fun all(saved: Boolean): Flow<MemoryPage> = flowOf(MemoryPage(today))
    override suspend fun loadMore(saved: Boolean): AppError? = null
    override suspend fun refresh(saved: Boolean): AppError? = null
    override suspend fun one(id: RemoteId): Memory? = today.firstOrNull { it.id == id }
    override suspend fun those(ids: List<RemoteId>): List<Memory> = ids.mapNotNull { id -> today.firstOrNull { it.id == id } }
    override fun again() = Unit
    override suspend fun markSeen(id: RemoteId) = Unit
    override suspend fun setSaved(id: RemoteId, on: Boolean): AppError? = null
  }

  companion object {
    private val NOW = LocalDate.of(2026, 12, 10).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    private const val DAY = 86_400_000L
    private val NAMES = listOf("Anna", "Ben", "Clara", "David", "Eva", "Felix")
    private val PEOPLE = listOf("Anna", "Ben", "Clara", "David", "Eva", "Felix", "Greta", "Hugo", "Ida", "Jonas", "Kim", "Lena", "Mia")
    private val ALBUMS = listOf("Kyoto", "Summer", "Garden", "Family", "Coast", "Snow")
    private val SPACES = listOf("Family", "Climbing club", "Neighbours", "Trip to Porto", "Kindergarten", "Work")
    private val COLORS = listOf("primary", "pink", "red", "yellow", "blue", "green", "purple", "orange", "gray", "amber")
  }
}

/** A photo of the made-up library through the app's own pipeline, as the server's covers and crops are; null where it cannot be had. */
suspend fun Images.cover(id: RemoteId, side: Int): ImageBitmap? = try {
  loader.load(ImageRequest(ImageSubject.Photo(AssetRef(RowKey(id.high, id.low), id), version = 0), ImagePurpose.Cell, side)).picture.asImageBitmap()
} catch (_: ImageError) {
  null
}

/** Library Cleanup's server: today has photos in seven years, and the rest is never asked while the harness runs. */
class BenchCleanupServer : CleanupServer {
  override suspend fun calendar(): CleanupCalendar {
    delay(20)
    return CleanupCalendar(emptyList(), 3, 41)
  }

  override suspend fun rewindYears(monthDay: Int): List<RewindYear> {
    delay(20)
    return (0 until 7).map { RewindYear(2025 - it, 12 + it * 5) }
  }

  private fun never(): Nothing = throw UnsupportedOperationException("not asked while the harness runs")

  override suspend fun rewindPhotos(monthDay: Int, year: Int) = never()
  override suspend fun page(queue: CleanupQueue, cursor: String?, limit: Int, filters: CleanupFilters?) = never()
  override suspend fun count(queue: CleanupQueue, filters: CleanupFilters?) = never()
  override suspend fun trash() = never()
  override suspend fun commit(queue: CleanupQueue, trash: List<RemoteId>, favorite: List<RemoteId>, keep: List<RemoteId>, completeMonthDay: Int?) = never()
  override suspend fun lookup(ids: List<RemoteId>) = never()
  override suspend fun duplicates() = never()
  override suspend fun resolve(groups: List<ResolveGroup>) = never()
  override suspend fun dismiss(group: RemoteId) = never()
  override suspend fun details(id: RemoteId) = never()
  override suspend fun albumsOf(id: RemoteId) = never()
}

