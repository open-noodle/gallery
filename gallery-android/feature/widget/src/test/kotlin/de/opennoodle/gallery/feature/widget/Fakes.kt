package de.opennoodle.gallery.feature.widget

import android.graphics.Bitmap
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.ServerList
import de.opennoodle.gallery.core.api.ServerListState
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.memories.DayMemory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import java.time.LocalDate
import java.time.ZoneOffset

internal fun id(n: Int) = RemoteId(0, n.toLong())

internal val anna = AccountKey(id(1001), "anna")
internal val ben = AccountKey(id(1002), "ben")

/** [n] is its id, its row and the day of January 2020 it was taken on. */
internal fun photo(
  n: Int, kind: AssetKind = AssetKind.Image, visibility: AssetVisibility? = AssetVisibility.Timeline, deletedAt: Long? = null, onServer: Boolean = true,
  owner: AccountKey = anna, favorite: Boolean = false, uploadedAt: Long? = null,
) = AssetDetails(
  ref = AssetRef(RowKey(0, n.toLong()), if (onServer) id(n) else null, if (onServer) null else DeviceKey("external", "1", n.toLong())), owner = owner.userId, kind = kind, name = "IMG_$n.jpg",
  createdAt = 0, localDateTime = LocalDate.of(2020, 1, 1).plusDays(n - 1L).atTime(23, 30).toInstant(ZoneOffset.UTC).toEpochMilli(), width = 400, height = 300,
  durationMs = null, isFavorite = favorite, isEdited = false, motionVideo = null, isMotion = false, isAnimated = false, visibility = visibility,
  deletedAt = deletedAt, uploadedAt = uploadedAt, stack = null, library = null, thumbHash = null, deviceVersion = null, orientation = 0,
)

internal class FakeSessions(account: AccountKey? = anna) : SessionPort {
  override val state = MutableStateFlow(if (account == null) SessionState.SignedOut else SessionState.Active(Session(account, 1)))

  /** Runs after the work and before its result is kept. */
  var meanwhile: suspend () -> Unit = {}

  override suspend fun signIn(account: AccountKey, secret: SessionSecret): Session = error("not here")
  override suspend fun signOut() {
    state.value = SessionState.SignedOut
  }

  override suspend fun onUnauthorized(session: Session, fromVerifiedServer: Boolean) = Unit

  override suspend fun <T> run(session: Session, work: suspend () -> T, commit: suspend (T) -> Unit): Outcome {
    val result = work()
    meanwhile()
    if (state.value != SessionState.Active(session)) return Outcome.Dropped
    commit(result)
    return Outcome.Committed
  }
}

internal class FakePhotos(val library: MutableList<AssetDetails> = ArrayList()) : WidgetPhotos {
  val favorites = ArrayList<AssetDetails>()
  val albums = HashMap<RemoteId, List<AssetDetails>>()
  val spaces = HashMap<RemoteId, List<AssetDetails>>()
  val people = HashMap<RemoteId, List<AssetDetails>>()

  /** Synced, and in no list: a Space person's, which only the server names. */
  val elsewhere = ArrayList<AssetDetails>()

  override suspend fun random(choice: PhotoChoice, count: Int) = when (choice) {
    PhotoChoice.All -> library
    PhotoChoice.Favorites -> favorites
    is PhotoChoice.Album -> albums[choice.id].orEmpty()
    is PhotoChoice.Space -> spaces[choice.id].orEmpty()
    is PhotoChoice.Person -> people[choice.id].orEmpty()
    is PhotoChoice.SpacePerson, is PhotoChoice.Birthdays, is PhotoChoice.Unknown, PhotoChoice.Spaces -> emptyList()
  }.take(count)

  /** An album's, a Space's or a person's, newest added first. */
  override suspend fun newest(choice: PhotoChoice, count: Int) = when (choice) {
    is PhotoChoice.Album -> albums[choice.id].orEmpty()
    is PhotoChoice.Space -> spaces[choice.id].orEmpty()
    is PhotoChoice.Person -> people[choice.id].orEmpty()
    else -> emptyList()
  }.sortedByDescending { it.uploadedAt ?: it.createdAt }.take(count)

  /** Those of every list that are here. */
  override suspend fun among(assets: Collection<RemoteId>) =
    (library + favorites + albums.values.flatten() + spaces.values.flatten() + people.values.flatten() + elsewhere).filter { it.ref.remote in assets }.distinctBy { it.ref.remote }
}

internal class FakeServer : WidgetServer {
  var memories: List<DayMemory> = emptyList()
  val refused = HashSet<RemoteId>()

  /** Null: it answers. */
  var error: AppError? = null
  val asked = ArrayList<String>()

  override suspend fun memories(session: Session, day: LocalDate): List<DayMemory> {
    asked += "memories $day"
    error?.let { throw AppException(it) }
    return memories
  }

  override suspend fun mayShow(session: Session, asset: RemoteId): Boolean {
    asked += "photo ${asset.low}"
    error?.let { throw AppException(it) }
    return asset !in refused
  }
}

internal fun bitmap(width: Int = 40, height: Int = 30, color: Int = 0xFF3366CC.toInt()): Bitmap =
  Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

internal class FakeTimelines : TimelinePort {
  val scopes = HashMap<TimelineScope, MutableStateFlow<TimelineState>>()
  val details = HashMap<RowKey, AssetDetails>()
  val closed = ArrayList<TimelineScope>()

  fun put(scope: TimelineScope, photos: List<AssetDetails>) {
    photos.forEach { details[it.ref.row] = it }
    scopes.getOrPut(scope) { MutableStateFlow(TimelineState.Loading) }.value = TimelineState.Ready(index(photos))
  }

  /** A scope that was put, or those of the photos put anywhere that a list names, as the database finds them. */
  override fun open(scope: TimelineScope): TimelineSource? {
    val state = scopes[scope]
      ?: (scope as? TimelineScope.RemoteAssets)?.let { named -> MutableStateFlow<TimelineState>(TimelineState.Ready(index(details.values.filter { it.ref.remote in named.assets }.sortedBy { it.ref.row.low }))) }
      ?: return null
    return object : TimelineSource {
      override val scope = scope
      override val capabilities = emptySet<de.opennoodle.gallery.core.api.TimelineCapability>()
      override val state = state
      override val changes: Flow<RowChange> = emptyFlow()
      override suspend fun details(rows: Collection<RowKey>) = rows.mapNotNull { this@FakeTimelines.details[it] }
      override fun refresh() = Unit
      override fun close() {
        closed += scope
      }
    }
  }

  override suspend fun rowOf(asset: RemoteId): RowKey? = null

  private fun index(photos: List<AssetDetails>) = IndexSnapshot(
    1, photos.size, null, LongArray(photos.size) { photos[it].ref.row.low }, IntArray(photos.size), IntArray(photos.size),
    IntArray(photos.size) {
      (if (photos[it].kind == AssetKind.Video) TileFlags.VIDEO else 0) or (if (photos[it].ref.remote != null) TileFlags.ON_SERVER else TileFlags.ON_DEVICE)
    },
    if (photos.isEmpty()) IntArray(0) else intArrayOf(0),
  )
}

internal fun <T> blocking(block: suspend () -> T): T = runBlocking { block() }

/** What the writer reads besides photos, as a test sets it; [asked] the server's questions, in order. */
internal class FakeLibrary : ShelfLibrary {
  var spaces: List<ShelfSpace>? = emptyList()
  var people: List<ShelfPerson>? = emptyList()
  val spacePeople = HashMap<Pair<RemoteId, RemoteId>, List<RemoteId>?>()
  val facts = HashMap<RemoteId, ShelfPhotoFacts>()
  val asked = ArrayList<String>()

  override suspend fun spaces() = spaces

  override suspend fun people(): List<ShelfPerson>? {
    asked += "people"
    return people
  }

  /** A Space's own people, by Space. */
  val ofSpaces = HashMap<RemoteId, List<ShelfPerson>?>()

  override suspend fun spacePeople(space: RemoteId): List<ShelfPerson>? {
    asked += "space people ${space.low}"
    return ofSpaces[space]
  }

  override suspend fun spacePersonPhotos(space: RemoteId, person: RemoteId): List<RemoteId>? {
    asked += "space person ${person.low}"
    return spacePeople[space to person]
  }

  override suspend fun facts(asset: RemoteId) = facts[asset]

  val albumCounts = HashMap<RemoteId, Int>()

  override suspend fun albumCount(album: RemoteId) = albumCounts[album]

  /** The Cleanup overview's figures, as the server would give them now; null: it does not answer. */
  var cleanup: ShelfCleanup? = null

  override suspend fun cleanup(): ShelfCleanup? {
    asked += "cleanup"
    return cleanup
  }
}

/** A list of the server's that holds [value] and reads nothing; [refreshes] counts the reads asked for. */
class FakeServerList<T>(value: T? = null) : ServerList<T> {
  override val state = MutableStateFlow(ServerListState(value))
  var refreshes = 0
  var next: T? = null

  override suspend fun refresh(): AppError? {
    refreshes++
    next?.let { state.value = ServerListState(it) }
    return null
  }

  override suspend fun loadMore(): AppError? = null

  override suspend fun patch(change: (T) -> T) = Unit
}
