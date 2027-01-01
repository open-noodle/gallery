package de.opennoodle.gallery.feature.people

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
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
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.CollectionContext
import de.opennoodle.gallery.core.api.CollectionLists
import de.opennoodle.gallery.core.api.CollectionResult
import de.opennoodle.gallery.core.api.CollectionTarget
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.HidePreview
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.api.NamesakeScope
import de.opennoodle.gallery.core.api.Partners
import de.opennoodle.gallery.core.api.PendingUpload
import de.opennoodle.gallery.core.api.PeopleCollection
import de.opennoodle.gallery.core.api.PeopleList
import de.opennoodle.gallery.core.api.PeopleOrigin
import de.opennoodle.gallery.core.api.PeopleQuery
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonDetails
import de.opennoodle.gallery.core.api.PersonPhotos
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.api.RemovableSpace
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.api.SpaceAlbums
import de.opennoodle.gallery.core.api.SpaceRemoval
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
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
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import java.util.UUID

val Phone = DpSize(412.dp, 915.dp)
val PhoneLying = DpSize(915.dp, 412.dp)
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
fun person(name: String, title: String = name, space: String? = null, photos: Int? = null, pet: Boolean = false, favorite: Boolean = false, birth: java.time.LocalDate? = null) =
  Person(PersonRef(id(name), space?.let(::id)), title, birth, 7, photos, favorite, pet)

fun space(name: String, role: SpaceRole?) =
  Space(id(name), name, null, null, id("somebody"), null, null, true, true, null, 0, 0, emptyList(), 0, 0, emptyList(), role, true)

val everything = Capabilities(Capability.entries.toSet(), loaded = true)
fun context(online: Boolean = true, capabilities: Capabilities = everything, readOnly: Boolean = false) =
  CollectionContext(id("me"), capabilities, Policy(readOnly = readOnly), online)

fun people(vararg people: Person, origin: PeopleOrigin = PeopleOrigin.Server, readAt: Long? = 1_767_225_600_000, error: AppError? = null) =
  PeopleList(people.toList(), origin, readAt, false, error)

fun peopleState(
  list: PeopleList, query: PeopleQuery = PeopleQuery(), online: Boolean = true, capabilities: Capabilities = everything, spaces: List<Space> = emptyList(), only: RemoteId? = null,
) = PeopleState(list, query, EditRules(context(online, capabilities), spaces.associateBy { it.id }, only))

/** Faces that are there at once, drawn. [missing] have none. */
class DrawnFaces(var missing: Set<RemoteId> = emptySet()) : FacePictures {
  val asked = ArrayList<FaceKey>()
  override fun peek(key: FaceKey): ImageBitmap? = if (key.person.id in missing) null else drawn(key)
  override suspend fun load(key: FaceKey): ImageBitmap? = peek(key).also { asked += key }

  private fun drawn(key: FaceKey): ImageBitmap {
    val bitmap = Bitmap.createBitmap(key.side, key.side, Bitmap.Config.ARGB_8888)
    Canvas(bitmap).drawColor(Color.HSVToColor(floatArrayOf((key.person.id.high and 0xff) * 1.4f, .35f, .85f)))
    return bitmap.asImageBitmap()
  }
}

fun snapshot(size: Int) = IndexSnapshot(
  1, size, null, LongArray(size) { it + 1L }, IntArray(size) { 19_800 - it / 5 },
  IntArray(size) { (0xFF000000 or (0x9FB0C0L + it * 0x030709L and 0xFFFFFF)).toInt() }, IntArray(size), IntArray((size + 4) / 5) { it * 5 },
)

class FakeSettings(first: AppSettings = AppSettings()) : AppSettingsPort {
  override val state = MutableStateFlow(first)
  override fun change(edit: (AppSettings) -> AppSettings) {
    state.value = edit(state.value)
  }
}

class FakePeople : PeopleCollection {
  val lists = MutableStateFlow<Map<PeopleQuery, PeopleList>>(emptyMap())
  val asked = ArrayList<Pair<PeopleQuery, RemoteId?>>()
  val details = MutableStateFlow(PersonDetails())
  val shown = MutableStateFlow(PersonPhotos())
  var photosOf: PersonRef? = null
  var agains = 0
  override fun list(query: PeopleQuery, space: RemoteId?): Flow<PeopleList> {
    asked += query to space
    return lists.map { it[query] ?: PeopleList() }
  }

  var personAsked = 0

  /** How often it is read, not called. */
  override fun person(ref: PersonRef): Flow<PersonDetails> = details.onStart { personAsked++ }
  override fun photos(ref: PersonRef): Flow<PersonPhotos> {
    photosOf = ref
    return shown
  }

  val among = ArrayList<NamesakeScope>()
  override suspend fun namesake(ref: PersonRef, name: String, scope: NamesakeScope): Person? {
    among += scope
    return null
  }

  override suspend fun on(asset: RemoteId, owner: RemoteId?) = emptyList<Person>()
  override fun again() {
    agains++
  }
}

class FakeCollections(override val people: FakePeople = FakePeople()) : CollectionsPort {
  override val spaces = MutableStateFlow<List<Space>>(emptyList())
  val changes = ArrayList<CollectionChange>()
  var answer: AppError? = null

  override fun start(change: CollectionChange): Deferred<CollectionResult> {
    changes += change
    return CompletableDeferred(CollectionResult(answer))
  }

  override val albums: Flow<List<Album>> = emptyFlow()
  override val partners: Flow<Partners> = emptyFlow()
  override val lists: CollectionLists get() = error("")
  override fun album(id: RemoteId): Flow<AlbumDetails?> = emptyFlow()
  override suspend fun rowsOf(album: RemoteId): Set<RowKey> = error("")
  override suspend fun albumsWith(asset: RemoteId): List<Album> = error("")
  override fun space(id: RemoteId): Flow<Space?> = flowOf(null)
  override fun spaceAlbums(space: RemoteId): Flow<SpaceAlbums> = emptyFlow()
  override suspend fun removableSpaces(assets: Collection<RemoteId>): List<RemovableSpace> = error("")
  override suspend fun spaceOf(asset: RemoteId): RemoteId? = error("")
  override fun add(target: CollectionTarget, photos: List<AssetRef>): Deferred<AddResult> = error("")
  override suspend fun addToSpace(space: RemoteId, assets: List<RemoteId>): MutationResult = error("")
  override suspend fun removeFromSpace(space: RemoteId, assets: List<RemoteId>): SpaceRemoval = error("")
  override suspend fun hidePreview(space: RemoteId, album: RemoteId?): HidePreview? = error("")
  override fun pendingUploads(target: CollectionTarget): Flow<List<PendingUpload>> = emptyFlow()
}

class FakeTimelines : TimelinePort {
  class Source(override val scope: TimelineScope) : TimelineSource {
    override val capabilities = emptySet<de.opennoodle.gallery.core.api.TimelineCapability>()
    override val state = MutableStateFlow<TimelineState>(TimelineState.Loading)
    override val changes: Flow<RowChange> = emptyFlow()
    var isClosed = false
    var refreshed = 0
    override suspend fun details(rows: Collection<RowKey>): List<AssetDetails> = emptyList()
    override fun refresh() {
      refreshed++
    }

    override fun close() {
      isClosed = true
    }
  }

  val opened = ArrayList<Source>()
  override fun open(scope: TimelineScope) = Source(scope).also { opened += it }
  override suspend fun rowOf(asset: RemoteId): RowKey? = null
}
