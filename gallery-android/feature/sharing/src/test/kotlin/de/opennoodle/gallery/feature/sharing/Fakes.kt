package de.opennoodle.gallery.feature.sharing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.AlbumDetails
import de.opennoodle.gallery.core.api.AlbumOrder
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.CollectionContext
import de.opennoodle.gallery.core.api.CollectionLists
import de.opennoodle.gallery.core.api.CollectionResult
import de.opennoodle.gallery.core.api.CollectionUser
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.Partner
import de.opennoodle.gallery.core.api.Partners
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.ServerList
import de.opennoodle.gallery.core.api.ServerListState
import de.opennoodle.gallery.core.api.ServerUser
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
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
import de.opennoodle.gallery.core.rest.activity.Activities
import de.opennoodle.gallery.core.rest.activity.Activity
import de.opennoodle.gallery.core.rest.activity.ActivityType
import de.opennoodle.gallery.core.rest.links.LinkDraft
import de.opennoodle.gallery.core.rest.links.LinkOptions
import de.opennoodle.gallery.core.rest.links.LinkResult
import de.opennoodle.gallery.core.rest.links.SharedLink
import de.opennoodle.gallery.core.rest.links.SharedLinks
import de.opennoodle.gallery.feature.sharing.links.LinkOutlet
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.design.theme.ColorPreset
import de.opennoodle.gallery.ui.design.theme.ThemeSettings
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import java.lang.reflect.Proxy
import java.time.Instant
import java.util.UUID

fun id(name: String): RemoteId = RemoteId.parse(UUID.nameUUIDFromBytes(name.toByteArray()).toString())!!

val NOW: Long = Instant.parse("2026-12-01T12:00:00Z").toEpochMilli()
const val HOUR = 3_600_000L
const val DAY = 24 * HOUR

fun context(online: Boolean = true, readOnly: Boolean = false) =
  CollectionContext(id("me"), Capabilities(Capability.entries.toSet(), true), Policy(readOnly = readOnly), online)

inline fun <reified T> nothing(): T = Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ -> error("not in this test: ${method.name}") } as T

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

  fun stale(value: T, since: Long) {
    current.value = ServerListState(value, since, error = AppError.Unreachable)
  }
}

class FakeLinks(vararg links: SharedLink) : SharedLinks {
  override val all = FakeList<List<SharedLink>>(links.toList())
  override var knowsSpaces = true
  val calls = ArrayList<Any>()

  /** Null waits. */
  var answer: ((Any) -> LinkResult)? = { LinkResult(null, link("new")) }
  var waiting = ArrayList<CompletableDeferred<LinkResult>>()

  private fun say(what: Any): Deferred<LinkResult> {
    calls += what
    val said = answer
    return CompletableDeferred<LinkResult>().also { if (said != null) it.complete(said(what)) else waiting += it }
  }

  override fun create(draft: LinkDraft) = say(draft)
  override fun edit(link: SharedLink, options: LinkOptions) = say(link to options)
  override fun delete(link: RemoteId): Deferred<LinkResult> {
    val result = say(link)
    if (result.isCompleted && answer?.invoke(link)?.isSuccess == true) all.set(all.current.value.value.orEmpty().filter { it.id != link })
    return result
  }
}

fun link(name: String, options: LinkOptions = LinkOptions(), album: String? = null) =
  SharedLink(id(name), "key-$name", album != null, album, null, id("photo $name"), options, NOW - DAY)

class FakeOutlet : LinkOutlet {
  val copied = ArrayList<String>()
  val shared = ArrayList<String>()
  var server: String? = "https://photos.test"
  override fun addressOf(link: SharedLink): String? = server?.let { link.address(it, null) }
  override fun copy(address: String) {
    copied += address
  }

  override fun share(address: String) {
    shared += address
  }
}

class FakeActivities : Activities {
  val album = FakeList<List<Activity>>(emptyList())
  val photo = FakeList<List<Activity>>(emptyList())
  val calls = ArrayList<String>()
  var answer: AppError? = null
  var gate: CompletableDeferred<AppError?>? = null
  override fun of(album: RemoteId, asset: RemoteId?) = if (asset == null) this.album else photo
  private fun say(what: String): Deferred<AppError?> {
    calls += what
    return gate ?: CompletableDeferred(answer)
  }

  override fun comment(album: RemoteId, asset: RemoteId?, text: String) = say("comment ${asset != null} $text")
  override fun like(album: RemoteId, asset: RemoteId?) = say("like ${asset != null}")
  override fun remove(activity: Activity) = say("remove ${activity.text}")
}

fun said(text: String, by: String = "ben", at: Long = NOW - 5 * 60_000, asset: String? = null) =
  Activity(id(text), id("album"), asset?.let(::id), ActivityType.Comment, text, at, ServerUser(id(by), by.replaceFirstChar(Char::uppercase), "", if (by == "me") "green" else "pink"))

fun liked(by: String = "ben", at: Long = NOW - 2 * HOUR, asset: String? = null) =
  Activity(id("like $by $asset"), id("album"), asset?.let(::id), ActivityType.Like, "", at, ServerUser(id(by), by.replaceFirstChar(Char::uppercase), "", "orange"))

class FakeCollections : CollectionsPort by nothing() {
  val users = FakeList<List<ServerUser>>(emptyList())
  val known = MutableStateFlow<Partners?>(Partners.None)
  val details = HashMap<RemoteId, MutableStateFlow<AlbumDetails?>>()
  val changes = ArrayList<CollectionChange>()
  var answer: AppError? = null
  var gate: CompletableDeferred<CollectionResult>? = null
  override val lists: CollectionLists = object : CollectionLists by nothing() {
    override val users = this@FakeCollections.users
  }
  override val partners: Flow<Partners> get() = kotlinx.coroutines.flow.flow { known.collect { if (it != null) emit(it) } }
  override fun album(id: RemoteId): Flow<AlbumDetails?> = details.getOrPut(id) { MutableStateFlow(null) }
  override fun start(change: CollectionChange): Deferred<CollectionResult> {
    changes += change
    return gate ?: CompletableDeferred(CollectionResult(answer))
  }
}

fun user(name: String) = CollectionUser(id(name), name, "${name.lowercase().replace(' ', '.')}@test.local", "blue", false, 0)
fun partner(name: String, shown: Boolean = false) = Partner(user(name), shown)

fun album(name: String = "Alps", role: AlbumRole? = AlbumRole.Editor, enabled: Boolean = true) = AlbumDetails(
  Album(id("album"), name, "", 0, 0, null, enabled, AlbumOrder.NewestFirst, 3, null, null, user("Ben"), role, true), emptyList(),
)

/** Pictures that are one color each. */
object PaintedPictures : SharingPictures {
  private fun paint(color: Long): ImageBitmap = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(Color(color).toArgb()) }.asImageBitmap()
  override suspend fun photo(asset: RemoteId, side: Int) = paint(listOf(0xFF5B8DB8, 0xFF8FB18A, 0xFFC9A36A, 0xFFB8748C)[(asset.low and 3).toInt()])
  override suspend fun avatar(user: RemoteId, version: Long): ImageBitmap? = null
}

class FakeTimelines(private val photos: Int) : TimelinePort {
  val opened = ArrayList<TimelineScope>()
  var closed = 0
  val state = MutableStateFlow<TimelineState>(TimelineState.Ready(snapshot(photos)))
  override fun open(scope: TimelineScope): TimelineSource {
    opened += scope
    return object : TimelineSource {
      override val scope = scope
      override val capabilities = emptySet<TimelineCapability>()
      override val state = this@FakeTimelines.state
      override val changes = emptyFlow<RowChange>()
      override suspend fun details(rows: Collection<RowKey>) = rows.map { details(it) }
      override fun refresh() = Unit
      override fun close() {
        closed++
      }
    }
  }

  override suspend fun rowOf(asset: RemoteId): RowKey? = null

  companion object {
    fun snapshot(photos: Int) = IndexSnapshot(1, photos, null, LongArray(photos) { it + 1L }, IntArray(photos) { 20_000 }, IntArray(photos), IntArray(photos), if (photos == 0) IntArray(0) else intArrayOf(0))
    fun details(row: RowKey) = AssetDetails(
      AssetRef(row, RemoteId(1, row.low)), id("ben"), AssetKind.Image, "x.jpg", 0, 0, null, null, null, false, false, null, false, false, AssetVisibility.Timeline, null, null, null, null,
      null, null, 0,
    )
  }
}

@Composable
fun Stage(dark: Boolean = false, haptics: Boolean = true, content: @Composable () -> Unit) {
  val view = LocalView.current
  ProvideStrings(rememberStringsLoader()) {
    CompositionLocalProvider(LocalHaptics provides Haptics(if (haptics) view else null), LocalClock provides { NOW }) {
      GalleryTheme(ThemeSettings(preset = ColorPreset.Green, colorful = !dark), content)
    }
  }
}

/** Times are written in the zone of the phone. */
class InUtc : org.junit.rules.ExternalResource() {
  private val before = java.util.TimeZone.getDefault()
  override fun before() = java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
  override fun after() = java.util.TimeZone.setDefault(before)
}
