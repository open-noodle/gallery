package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.AlbumSelection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/**
 * A database on disk and a vocabulary for "Given": everything has a short name, from which its id and its bytes follow.
 * Assets are named `mine`, device files too, so that a timeline reads as a list of names.
 */
class World(val db: CoreDatabase, val path: String) {
  private val names = HashMap<RemoteId, String>()
  private val files = HashMap<Long, String>()
  val viewer = "viewer"
  val session = Session(AccountKey(id(viewer), "here"), 1)
  var zone: ZoneId = ZoneId.of("Europe/Berlin")
  private var mediaId = 100L

  fun id(name: String): RemoteId = RemoteId.parse(UUID.nameUUIDFromBytes(name.toByteArray()).toString())!!.also { names[it] = name }
  fun nameOf(id: RemoteId) = names.getValue(id)

  suspend fun asset(
    name: String,
    owner: String = viewer,
    at: String = NOON,
    local: String? = at,
    checksum: String = "bytes of $name",
    visibility: String = "timeline",
    deleted: Boolean = false,
    /** When it went to the trash; [at] when only [deleted] is said. */
    deletedAt: String? = null,
    stack: String? = null,
    library: String? = null,
    type: String = "image",
    favorite: Boolean = false,
    livePhoto: String? = null,
    thumbHash: ByteArray? = null,
    width: Int? = 4000,
    height: Int? = 3000,
    aiStar: Boolean? = null,
  ) = db.write {
    upsertAssets(
      listOf(
        RemoteAssetRow(
          id(name), id(owner), sha1(checksum), "$name.jpg", type, visibility, millis(at), millis(at), millis(at),
          local?.let(::millis), deletedAt?.let(::millis) ?: if (deleted) millis(at) else null, width, height, null, favorite, false, livePhoto?.let(::id),
          stack?.let(::id), library?.let(::id), thumbHash, aiStar,
        ),
      ),
      id(viewer), millis(NOW), zone,
    )
  }

  suspend fun partner(name: String, inTimeline: Boolean = true) =
    db.write { upsert(RemoteTable.Partner, id(name), id(viewer), inTimeline) }

  suspend fun member(space: String, user: String = viewer, shown: Boolean = true, role: String = "viewer") =
    db.write { upsert(RemoteTable.SharedSpaceMember, id(space), id(user), role, 0L, shown) }

  suspend fun inSpace(space: String, vararg assets: String) =
    db.write { for (asset in assets) upsert(RemoteTable.SharedSpaceAsset, id(space), id(asset)) }

  suspend fun linkLibrary(space: String, library: String) =
    db.write { upsert(RemoteTable.SharedSpaceLibrary, id(space), id(library), null, 0L) }

  suspend fun linkAlbum(space: String, album: String, shown: Boolean = true) =
    db.write { upsert(RemoteTable.SharedSpaceAlbumLink, id(space), id(album), shown, null, null, 0L, 0L) }

  suspend fun inAlbum(album: String, vararg assets: String) =
    db.write { for (asset in assets) upsert(RemoteTable.SharedSpaceAlbumAsset, id(album), id(asset)) }

  suspend fun hide(space: String, album: String, user: String = viewer) =
    db.write { upsert(RemoteTable.SharedSpaceAlbumHidden, id(space), id(album), id(user)) }

  suspend fun stack(name: String, cover: String, owner: String = viewer) =
    db.write { upsert(RemoteTable.Stack, id(name), 0L, 0L, id(owner), id(cover)) }

  suspend fun deleteAsset(name: String) = db.write { delete(RemoteTable.RemoteAsset, id(name)) }

  /** An album is one bucket of the device. */
  suspend fun album(name: String, selection: AlbumSelection? = null, camera: Boolean = false) = db.write {
    putDeviceAlbum("external_primary", name, name, camera, 0)
    if (selection != null) chooseAlbum(session.account, "external_primary", name, selection)
  }

  suspend fun file(
    name: String,
    album: String,
    at: String = NOON,
    checksum: String? = "bytes of $name",
    type: String = "image",
    style: String = "image",
    extension: String = ".jpg",
    favorite: Boolean = false,
    size: Long = 1_000,
  ): Long = db.write {
    val key = single("SELECT album_key FROM device_album WHERE bucket_id = ?1", album) { it.long(0) }!!
    val row = putDeviceAsset(
      DeviceAssetRow(
        DeviceKey("external_primary", "v1", mediaId++), key, name, extension, type, style, size, millis(at), 1, millis(at), isFavorite = favorite,
      ),
      zone,
    )!!
    if (checksum != null) setChecksum(row, size, millis(at), sha1(checksum))
    files[row] = name
    row
  }

  suspend fun completeSync() = db.write { completeSync(session, 0) }

  suspend fun snapshot(view: LibraryView = LibraryView.Both, account: AccountKey? = session.account): IndexSnapshot =
    db.read { MainTimeline(account, view).snapshot(this, 1) }

  /** The timeline in order, by name. */
  suspend fun timeline(view: LibraryView = LibraryView.Both, account: AccountKey? = session.account): List<String> {
    val snapshot = snapshot(view, account)
    val remote = db.read { query("SELECT row_key, id FROM remote_asset") { it.long(0) to nameOf(it.id(1)) }.toMap() }
    return List(snapshot.size) { i -> snapshot.keyLow(i).let { remote[it] ?: files.getValue(it) } }
  }

  fun fileName(row: Long) = files.getValue(row)

  companion object {
    const val NOON = "2024-01-01T12:00:00Z"
    const val NOW = "2026-01-01T00:00:00Z"
    fun millis(text: String) = Instant.parse(text).toEpochMilli()
    fun sha1(text: String): ByteArray = MessageDigest.getInstance("SHA-1").digest(text.toByteArray())
  }
}

/** Longer than anything takes, however busy the machine is: to be at its end is to have failed. In milliseconds. */
const val LONG = 120_000L

/** One test against a fresh file: WAL and the readers are the real ones. */
@OptIn(ExperimentalPathApi::class)
fun world(block: suspend World.() -> Unit) = runBlocking {
  val dir = Files.createTempDirectory("core-db")
  try {
    val path = dir.resolve("core.sqlite").toString()
    val db = CoreDatabase.open(BundledSQLiteDriver(), path)
    try {
      val world = World(db, path)
      db.write { startSession(world.session) }
      // A test that waits for what never comes is a failure, not a hang.
      withTimeout(5 * LONG) { world.block() }
    } finally {
      db.close()
    }
  } finally {
    dir.deleteRecursively()
  }
}
