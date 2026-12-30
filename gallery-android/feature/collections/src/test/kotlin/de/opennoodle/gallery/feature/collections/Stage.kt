package de.opennoodle.gallery.feature.collections

import de.opennoodle.gallery.core.api.AlbumTag
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DarkMode
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.LayoutDirection
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.then
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.AddResult
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.AlbumDetails
import de.opennoodle.gallery.core.api.AlbumLink
import de.opennoodle.gallery.core.api.AlbumMember
import de.opennoodle.gallery.core.api.AlbumOrder
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetMutationsPort
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.CollectionContext
import de.opennoodle.gallery.core.api.CollectionLists
import de.opennoodle.gallery.core.api.CollectionResult
import de.opennoodle.gallery.core.api.CollectionTarget
import de.opennoodle.gallery.core.api.CollectionUser
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.HidePreview
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.MemberManagement
import de.opennoodle.gallery.core.api.MemberPreference
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.api.Partners
import de.opennoodle.gallery.core.api.PendingUpload
import de.opennoodle.gallery.core.api.PeopleCollection
import de.opennoodle.gallery.core.api.RemovableSpace
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.ServerList
import de.opennoodle.gallery.core.api.ServerListState
import de.opennoodle.gallery.core.api.ServerMember
import de.opennoodle.gallery.core.api.ServerSpace
import de.opennoodle.gallery.core.api.ServerUser
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.api.SpaceAlbum
import de.opennoodle.gallery.core.api.SpaceAlbums
import de.opennoodle.gallery.core.api.SpaceFolder
import de.opennoodle.gallery.core.api.SpaceMember
import de.opennoodle.gallery.core.api.SpaceRemoval
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.AlbumRole
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import java.lang.reflect.Proxy
import java.time.Instant
import java.util.UUID

val Phone = DpSize(412.dp, 915.dp)
val Tablet = DpSize(800.dp, 1280.dp)

/** A window, as a person may have set it up. */
@Composable
fun Window(size: DpSize = Phone, dark: Boolean = false, fontScale: Float = 1f, language: String = "en", content: @Composable () -> Unit) {
  DeviceConfigurationOverride(
    DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(fontScale) then DeviceConfigurationOverride.DarkMode(dark) then
      DeviceConfigurationOverride.Locales(LocaleList(language)) then
      DeviceConfigurationOverride.LayoutDirection(if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr),
  ) {
    ProvideStrings(rememberStringsLoader()) {
      CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
        GalleryTheme { Box(Modifier.testTag("window")) { content() } }
      }
    }
  }
}

fun id(name: String): RemoteId = RemoteId.parse(UUID.nameUUIDFromBytes(name.toByteArray()).toString())!!

val NOW: Long = Instant.parse("2026-12-01T12:00:00Z").toEpochMilli()
const val DAY = 86_400_000L

val everything = Capabilities(Capability.entries.toSet(), true)

fun context(online: Boolean = true, readOnly: Boolean = false, capabilities: Capabilities = everything, viewer: String? = "me", tags: Boolean = false) =
  CollectionContext(viewer?.let(::id), capabilities, Policy(readOnly = readOnly), online, hasTags = tags)

inline fun <reified T> nothing(): T = Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ -> error("not in this test: ${method.name}") } as T

fun user(name: String) = CollectionUser(id(name), name.replaceFirstChar(Char::uppercase), "$name@test.local", "blue", false, 0)

fun album(
  name: String, owner: String = "me", role: AlbumRole? = if (owner == "me") AlbumRole.Owner else AlbumRole.Editor, photos: Int = 3, shared: Boolean = owner != "me",
  activity: Boolean = true, description: String = "", updatedAt: Long = NOW, createdAt: Long = NOW, lastAt: Long? = NOW, firstAt: Long? = NOW - DAY,
  pinned: Boolean = false,
) = Album(id(name), name, description, createdAt, updatedAt, null, activity, AlbumOrder.NewestFirst, photos, firstAt, lastAt, user(owner), role, shared, pinned)

fun details(album: Album, vararg members: Pair<String, AlbumRole?>) = AlbumDetails(album, members.map { (name, role) -> AlbumMember(user(name), role) })

fun member(name: String, role: SpaceRole?, shows: Boolean = true) = SpaceMember(user(name), role, NOW - DAY, shows)

/** As the server names them; null is a choice it does not know. */
fun serverMember(of: SpaceMember, person: Boolean? = null, favorites: Boolean? = null) = ServerMember(
  of.user.id, of.user.name, of.user.email, role = of.role?.name?.lowercase(), showsInTimeline = of.showsInTimeline,
  preferences = listOf(MemberPreference.SharePersonNames to person, MemberPreference.ShareFavorites to favorites).mapNotNull { (choice, on) -> on?.let { choice.wire to it } }.toMap(),
)

fun space(
  name: String, role: SpaceRole?, owner: String = if (role == SpaceRole.Owner) "me" else "ann", members: List<SpaceMember> = listOf(member(owner, SpaceRole.Owner)) +
    (if (owner == "me") emptyList() else listOf(member("me", role))),
  photos: Int = 10, albums: Int = 0, shows: Boolean = true, newPhotos: Int? = null, lastContributor: String? = null, management: MemberManagement? = null,
  description: String? = null,
) = Space(
  id(name), name, description, "blue", id(owner), null, null, true, true, NOW, NOW - DAY, NOW, members, photos, albums, emptyList(), role, shows, newPhotos, lastContributor, management,
)

fun spaceAlbum(name: String, space: String, folder: String? = null, photos: Int = 2, linkedAt: Long = NOW, shows: Boolean = true, hidden: Boolean = false) =
  SpaceAlbum(id(name), id(space), name, null, null, shows, hidden, folder?.let(::id), photos, linkedAt, NOW, NOW, NOW - DAY, NOW, AlbumOrder.NewestFirst)

/** One of the viewer's tags, on these albums. */
fun tag(value: String, vararg albums: String) = AlbumTag(id(value), value, albums.mapTo(HashSet(), ::id))

fun folder(name: String, parent: String? = null) = SpaceFolder(id(name), parent?.let(::id), name)

class FakeList<T>(value: T? = null) : ServerList<T> {
  val current = MutableStateFlow(if (value == null) ServerListState() else ServerListState(value, NOW))
  var refreshed = 0
  override val state: StateFlow<ServerListState<T>> = current
  override suspend fun refresh(): AppError? {
    refreshed++
    return null
  }

  override suspend fun loadMore(): AppError? = null
  override suspend fun patch(change: (T) -> T) {
    set(change(current.value.value ?: return))
  }

  fun set(value: T) {
    current.value = ServerListState(value, NOW)
  }

  fun missing(error: AppError = AppError.Unreachable) {
    current.value = ServerListState(error = error)
  }
}

/** Albums and spaces as a test sets them, and every change that is asked for. */
class FakeCollections : CollectionsPort {
  val albumList = MutableStateFlow<List<Album>?>(emptyList())
  val albumDetails = HashMap<RemoteId, MutableStateFlow<AlbumDetails?>>()
  val spaceList = MutableStateFlow<List<Space>?>(emptyList())
  val spaceDetails = HashMap<RemoteId, MutableStateFlow<Space?>>()
  val spaceAlbumList = HashMap<RemoteId, MutableStateFlow<SpaceAlbums>>()
  val changes = ArrayList<CollectionChange>()
  val added = ArrayList<Pair<CollectionTarget, List<AssetRef>>>()
  val removed = ArrayList<Pair<RemoteId, List<RemoteId>>>()
  var answer: (CollectionChange) -> CollectionResult = { CollectionResult(created = if (it is CollectionChange.CreateAlbum || it is CollectionChange.CreateSpace) id("new") else null) }
  /** Instead of [answer], one that comes when the test says so. */
  var later: ((CollectionChange) -> Deferred<CollectionResult>)? = null
  var addAnswer: (CollectionTarget, List<AssetRef>) -> AddResult = { _, photos -> AddResult(photos.mapNotNull { it.remote }, emptyList(), emptyList(), emptyMap(), emptyList()) }
  var removal: SpaceRemoval = SpaceRemoval(emptyList(), 0, emptyList())
  var removalError: AppError? = null
  var locked: Set<RowKey> = emptySet()
  val spacesList = FakeList<List<ServerSpace>>(emptyList())
  val spaceLists = HashMap<RemoteId, FakeList<ServerSpace>>()
  val memberLists = HashMap<RemoteId, FakeList<List<ServerMember>>>()
  val links = HashMap<RemoteId, FakeList<List<AlbumLink>>>()
  val users = FakeList<List<ServerUser>>(listOf(ServerUser(id("ben"), "Ben", "ben@test.local"), ServerUser(id("cleo"), "Cleo", "cleo@test.local")))

  override val people: PeopleCollection get() = nothing()
  override val albums: Flow<List<Album>> = kotlinx.coroutines.flow.flow { albumList.collect { if (it != null) emit(it) } }
  /** Albums and spaces whose own read has not come yet: their pages have only what their lists had. */
  val unread = MutableStateFlow<Set<RemoteId>>(emptySet())

  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  private fun <T> read(id: RemoteId, flow: Flow<T>): Flow<T> =
    unread.map { id in it }.distinctUntilChanged().flatMapLatest { if (it) kotlinx.coroutines.flow.flow { kotlinx.coroutines.awaitCancellation() } else flow }

  override fun album(id: RemoteId): Flow<AlbumDetails?> = read(id, albumDetails.getOrPut(id) { MutableStateFlow(null) })
  override suspend fun rowsOf(album: RemoteId): Set<RowKey> = locked
  override suspend fun albumsWith(asset: RemoteId): List<Album> = emptyList()
  override val spaces: Flow<List<Space>> = kotlinx.coroutines.flow.flow { spaceList.collect { if (it != null) emit(it) } }
  override fun space(id: RemoteId): Flow<Space?> = read(id, spaceDetails.getOrPut(id) { MutableStateFlow(null) })
  override fun spaceAlbums(space: RemoteId): Flow<SpaceAlbums> = spaceAlbumList.getOrPut(space) { MutableStateFlow(SpaceAlbums.None) }
  override suspend fun removableSpaces(assets: Collection<RemoteId>): List<RemovableSpace> = emptyList()
  override suspend fun spaceOf(asset: RemoteId): RemoteId? = null
  override val partners: Flow<Partners> = MutableStateFlow(Partners.None)
  val albumTags = FakeList<List<AlbumTag>>()
  override val lists: CollectionLists = object : CollectionLists by nothing() {
    override val albumTags = this@FakeCollections.albumTags
    override val spaces = spacesList
    override fun space(id: RemoteId) = spaceLists.getOrPut(id) { FakeList() }
    override fun members(space: RemoteId) = memberLists.getOrPut(space) { FakeList(emptyList()) }
    override fun albumLinks(album: RemoteId) = links.getOrPut(album) { FakeList(emptyList()) }
    override val users = this@FakeCollections.users
  }

  override fun start(change: CollectionChange): Deferred<CollectionResult> {
    changes += change
    return later?.invoke(change) ?: CompletableDeferred(answer(change))
  }

  override fun add(target: CollectionTarget, photos: List<AssetRef>): Deferred<AddResult> {
    added += target to photos
    return CompletableDeferred(addAnswer(target, photos))
  }

  override suspend fun addToSpace(space: RemoteId, assets: List<RemoteId>): MutationResult = error("not here")
  override suspend fun removeFromSpace(space: RemoteId, assets: List<RemoteId>): SpaceRemoval {
    removed += space to assets
    removalError?.let { throw de.opennoodle.gallery.core.model.AppException(it) }
    return removal
  }

  override suspend fun hidePreview(space: RemoteId, album: RemoteId?): HidePreview? = null
  override fun pendingUploads(target: CollectionTarget): Flow<List<PendingUpload>> = emptyFlow()

  fun showAlbum(details: AlbumDetails?, id: RemoteId = details?.album?.id ?: id("album")) {
    albumDetails.getOrPut(id) { MutableStateFlow(null) }.value = details
  }

  fun showSpace(space: Space?, id: RemoteId = space?.id ?: id("space")) {
    spaceDetails.getOrPut(id) { MutableStateFlow(null) }.value = space
  }
}

class FakeMutations : AssetMutationsPort {
  val asked = ArrayList<Mutation>()
  var failing = false
  override fun start(mutation: Mutation): Deferred<MutationResult> {
    asked += mutation
    return CompletableDeferred(if (failing) MutationResult(emptyList(), mutation.assets.associateWith { AppError.Unreachable }) else MutationResult(mutation.assets))
  }

  override suspend fun setProfilePicture(png: ByteArray): AppError? = null
}

class FakeSettings(first: AppSettings = AppSettings()) : AppSettingsPort {
  override val state = MutableStateFlow(first)
  override fun change(edit: (AppSettings) -> AppSettings) {
    state.value = edit(state.value)
  }
}

/** [photos] in each scope; the row's low half is the photo's. [owner] of all of them. */
class FakeTimelines(var photos: Int = 3, var owner: String = "me") : TimelinePort {
  val opened = ArrayList<TimelineScope>()
  val states = HashMap<TimelineScope, MutableStateFlow<TimelineState>>()
  override fun open(scope: TimelineScope): TimelineSource {
    opened += scope
    val state = states.getOrPut(scope) { MutableStateFlow(TimelineState.Ready(snapshot(photos))) }
    return object : TimelineSource {
      override val scope = scope
      override val capabilities = setOf(TimelineCapability.Days)
      override val state: StateFlow<TimelineState> = state
      override val changes = emptyFlow<RowChange>()
      override suspend fun details(rows: Collection<RowKey>) = rows.map { details(it, id(owner)) }
      override fun refresh() = Unit
    }
  }

  override suspend fun rowOf(asset: RemoteId): RowKey? = null

  companion object {
    fun snapshot(photos: Int) =
      IndexSnapshot(1, photos, null, LongArray(photos) { it + 1L }, IntArray(photos) { 20_000 }, IntArray(photos), IntArray(photos), if (photos == 0) IntArray(0) else intArrayOf(0))

    fun details(row: RowKey, owner: RemoteId?) = AssetDetails(
      AssetRef(row, RemoteId(1, row.low)), owner, AssetKind.Image, "x.jpg", 0, 0, null, null, null, false, false, null, false, false, AssetVisibility.Timeline, null, null,
      null, null, null, null, 0,
    )
  }
}

fun syncDone() = MutableStateFlow(SyncStatus(completedAt = NOW))

/** Photos as boxes: a tap opens, a long press selects, and while some are, a tap selects too. */
object PlainGrid : PhotoGrid {
  @OptIn(ExperimentalFoundationApi::class)
  @Composable
  override fun Photos(page: GridPage, header: @Composable () -> Unit) {
    val selection = page.selection
    val chosen by (selection?.state ?: MutableStateFlow(de.opennoodle.gallery.core.api.SelectionState.Empty)).collectAsState()
    LazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxSize().testTag("grid"), contentPadding = PaddingValues(top = page.top, bottom = page.bottom), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
      item("header", span = { GridItemSpan(maxLineSpan) }) { header() }
      items(page.snapshot.size, { it }) { i ->
        val on = selection?.contains(page.snapshot, i) == true
        Box(
          Modifier.aspectRatio(1f).background(if (on) Color.Blue else Color.Gray).testTag("tile:$i").combinedClickable(
            onClick = { if (selection != null && chosen.size > 0) selection.toggle(page.snapshot, i) else page.onOpen(page.snapshot.key(i)) },
            onLongClick = { selection?.toggle(page.snapshot, i) },
          ),
        )
      }
    }
  }
}

object NoPictures : CollectionPictures {
  override suspend fun photo(asset: RemoteId, side: Int): ImageBitmap? = null
  override suspend fun avatar(user: RemoteId, version: Long): ImageBitmap? = null
}

/** The app's English, read as the app reads it. Needs Robolectric. */
object EnglishStrings {
  val value: de.opennoodle.gallery.ui.design.strings.Strings by lazy {
    de.opennoodle.gallery.ui.design.strings.StringsLoader(androidx.test.core.app.ApplicationProvider.getApplicationContext()).load(de.opennoodle.gallery.ui.design.strings.AppLocale("en"))
  }
}
