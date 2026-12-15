package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import java.time.LocalDate
import java.time.ZoneId
import java.util.SplittableRandom

/**
 * A large library, the same one for every run. Of the assets 70% are the viewer's, 10% a partner's and 20% other members',
 * reached through spaces; 4% are trashed, archived or locked. Photos come in days of very different sizes over 15 years. Of the
 * device files 80% are uploaded, 5% not hashed yet.
 */
class Seed(
  private val assets: Int = 200_000,
  private val device: Int = 50_000,
  private val albums: Int = 2_000,
  private val spaces: Int = 50,
) {
  val viewer = RemoteId(0x1111_1111_1111_4111, 1)
  val partner = RemoteId(0x1111_1111_1111_4111, 2)
  val account = AccountKey(viewer, "seed")
  val session = Session(account, 1)
  val zone: ZoneId = ZoneId.of("Europe/Berlin")
  private val members = List(8) { RemoteId(0x1111_1111_1111_4111, 10L + it) }
  private val random = SplittableRandom(42)

  private fun id() = RemoteId(
    (random.nextLong() and -0xf001L) or 0x4000L, (random.nextLong() ushr 2) or Long.MIN_VALUE,
  )

  /** As `nextBytes`, which Android has from 12 on. */
  private fun bytes(size: Int): ByteArray {
    var word = 0L
    return ByteArray(size) { i ->
      word = if (i % 8 == 0) random.nextLong() else word ushr 8
      word.toByte()
    }
  }

  suspend fun fill(db: CoreDatabase) {
    db.write {
      startSession(session)
      for (user in listOf(viewer, partner) + members) {
        upsert(RemoteTable.User, user, "User", "user@example.com", true, 0L, "primary")
      }
      upsert(RemoteTable.Partner, partner, viewer, true)
    }
    val spaceIds = List(spaces) { id() }
    val albumIds = List(albums) { id() }
    val libraries = List(4) { id() }
    db.write {
      spaceIds.forEachIndexed { i, space ->
        upsert(RemoteTable.SharedSpace, space, "Space $i", null, null, viewer, null, null, true, false, null, 0L, 0L)
        // One space in ten is hidden from the timeline.
        upsert(RemoteTable.SharedSpaceMember, space, viewer, "editor", 0L, i % 10 != 9)
        for (member in members.take(1 + i % 8)) upsert(RemoteTable.SharedSpaceMember, space, member, "viewer", 0L, true)
      }
      albumIds.forEachIndexed { i, album ->
        upsert(RemoteTable.RemoteAlbum, album, "Album $i", "", 0L, 0L, null, true, false, "desc")
        // One album in twenty is linked into a space; every tenth of those the viewer hid.
        if (i % 20 == 0) {
          val space = spaceIds[(i / 20) % spaces]
          upsert(RemoteTable.SharedSpaceAlbum, album, "Album $i", "", null, 0L, 0L, true, "desc")
          upsert(RemoteTable.SharedSpaceAlbumLink, space, album, true, null, null, 0L, 0L)
          if (i % 200 == 0) upsert(RemoteTable.SharedSpaceAlbumHidden, space, album, viewer)
        }
      }
      libraries.forEachIndexed { i, library ->
        upsert(RemoteTable.Library, library, "Library $i", viewer, 0L, 0L)
        upsert(RemoteTable.SharedSpaceLibrary, spaceIds[i], library, null, 0L)
      }
    }
    val start = LocalDate.of(2011, 1, 1).toEpochDay() * DAY
    val uploaded = ArrayList<ByteArray>()
    var stack: RemoteId? = null
    var time = start + 15L * 365 * DAY
    val step = 15L * 365 * DAY / assets
    for (batch in (0 until assets).chunked(5_000)) {
      db.write {
        val rows = batch.map { i ->
          // Bursts: most photos follow the one before within a minute, some after days.
          time -= if (random.nextInt(8) == 0) random.nextLong(step * 15) else random.nextLong(60_000)
          val who = random.nextInt(10)
          val owner = if (who < 7) viewer else if (who < 8) partner else members[random.nextInt(members.size)]
          val inLibrary = owner == viewer && i % 50 == 0
          val shot = id()
          if (i % 40 == 0) {
            stack = id()
            upsert(RemoteTable.Stack, stack, 0L, 0L, owner, shot)
          } else if (i % 40 > 2) {
            stack = null
          }
          val checksum = bytes(20)
          if (owner == viewer && !inLibrary && uploaded.size < device * 8 / 10) uploaded += checksum
          RemoteAssetRow(
            id = shot, ownerId = owner, checksum = checksum, name = "IMG_$i.jpg", type = if (i % 12 == 0) "video" else "image",
            visibility = when (random.nextInt(100)) {
              0 -> "archive"
              1 -> "locked"
              2 -> "hidden"
              else -> "timeline"
            },
            createdAt = time, updatedAt = time, uploadedAt = time, localDateTime = time + 3_600_000,
            deletedAt = if (random.nextInt(100) == 0) time else null, width = 4000, height = 3000, isFavorite = i % 30 == 0,
            livePhotoVideoId = if (i % 15 == 0) id() else null, stackId = stack.takeIf { owner == viewer && i % 40 <= 2 },
            libraryId = if (inLibrary) libraries[i / 50 % libraries.size] else null, thumbHash = bytes(25),
          )
        }
        upsertAssets(rows, viewer, time, zone)
        for (row in rows) {
          val mine = row.ownerId == viewer
          if (!mine && row.ownerId != partner || mine && random.nextInt(5) == 0) {
            upsert(RemoteTable.SharedSpaceAsset, spaceIds[random.nextInt(if (mine) spaces else spaces * 9 / 10)], row.id)
          }
          if (random.nextInt(2) == 0) {
            val album = albumIds[random.nextInt(albums)]
            upsert(RemoteTable.RemoteAlbumAsset, album, row.id)
            if (random.nextInt(10) == 0) {
              upsert(RemoteTable.SharedSpaceAlbumAsset, albumIds[random.nextInt(albums / 20) * 20], row.id)
            }
          }
          upsert(
            RemoteTable.RemoteExif, row.id, "Berlin", "Berlin", "Germany", row.createdAt, "", 3000, 4000, "1/100", 2.8, 4_000_000,
            35.0, 52.5, 13.4, 100, "Make", "Model", "Lens", "1", "Europe/Berlin", null, null,
          )
        }
      }
    }
    fillDevice(db, uploaded)
    db.write { completeSync(session, 0) }
  }

  private suspend fun fillDevice(db: CoreDatabase, uploaded: List<ByteArray>) {
    val now = LocalDate.of(2026, 1, 1).toEpochDay() * DAY
    val keys = db.write {
      List(60) { i ->
        val key = putDeviceAlbum("external_primary", "bucket-$i", if (i == 0) "Camera" else "Album $i", i == 0, now)
        if (i in 0..4) chooseAlbum(account, "external_primary", "bucket-$i", AlbumSelection.Selected)
        key
      }
    }
    for (batch in (0 until device).chunked(5_000)) {
      db.write {
        for (i in batch) {
          val album = if (i % 10 < 6) keys[0] else keys[1 + random.nextInt(59)]
          val created = now - i * (4L * 365 * DAY / device)
          val row = putDeviceAsset(
            DeviceAssetRow(
              DeviceKey("external_primary", "v1", 1_000L + i), album, "IMG_$i.jpg", ".jpg", if (i % 12 == 0) "video" else "image",
              "image", 4_000_000, created, 1, created, 4000, 3000,
            ),
            zone,
          )!!
          val hash = if (i < uploaded.size) uploaded[i] else if (i % 20 == 0) null else bytes(20)
          if (hash != null) setChecksum(row, 4_000_000, created, hash)
        }
      }
    }
  }

  private companion object {
    const val DAY = 86_400_000L
  }
}
