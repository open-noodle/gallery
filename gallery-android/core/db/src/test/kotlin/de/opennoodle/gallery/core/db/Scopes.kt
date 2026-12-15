package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.GeoPoint
import java.time.ZoneId
import java.util.SplittableRandom

// The vocabulary of World for what the timelines other than the main one read.

suspend fun World.remoteAlbum(name: String, vararg assets: String, order: String = "desc") = db.write {
  upsert(RemoteTable.RemoteAlbum, id(name), name, "", 0L, 0L, null, true, false, order)
  for (asset in assets) upsert(RemoteTable.RemoteAlbumAsset, id(name), id(asset))
}

suspend fun World.city(asset: String, city: String?, at: GeoPoint? = null, country: String? = null) = db.write {
  upsert(
    RemoteTable.RemoteExif, id(asset), city, null, country, null, null, null, null, null, null, null, null, at?.latitude, at?.longitude, null, null, null,
    null, null, null, null, null,
  )
}

suspend fun World.taken(asset: String, latitude: Double, longitude: Double, city: String? = null) = city(asset, city, GeoPoint(latitude, longitude))

private var faces = 0

suspend fun World.face(person: String, asset: String, visible: Boolean = true, deleted: Boolean = false) = db.write {
  upsert(
    RemoteTable.AssetFace, id("face ${faces++}"), id(asset), id(person), 100, 100, 1, 1, 2, 2, "machine-learning", visible,
    if (deleted) 1L else null,
  )
}

suspend fun World.index(scope: TimelineScope, account: AccountKey? = session.account, zone: ZoneId = this.zone, now: Long = World.millis(World.NOW)): IndexSnapshot =
  db.read { indexQuery(scope, account, zone) { now }!!.snapshot(this, 1) }

/** By name, in order. */
suspend fun World.shows(scope: TimelineScope, account: AccountKey? = session.account): List<String> = names(index(scope, account))

suspend fun World.names(snapshot: IndexSnapshot): List<String> = names(List(snapshot.size, snapshot::keyLow))

suspend fun World.names(rows: List<Long>): List<String> {
  val remote = db.read { query("SELECT row_key, id FROM remote_asset") { it.long(0) to nameOf(it.id(1)) }.toMap() }
  return rows.map { remote[it] ?: runCatching { fileName(it) }.getOrDefault("gone") }
}

/** Forty photos on every kind of path. */
internal suspend fun World.everyPath(seed: Long) {
  val random = SplittableRandom(seed)
  fun chance(percent: Int) = random.nextInt(100) < percent
  fun <T> List<T>.any() = this[random.nextInt(size)]
  val owners = listOf(viewer, viewer, "partner", "shy", "peer")
  partner("partner")
  partner("shy", inTimeline = false)
  for (album in 0 until 3) remoteAlbum("album $album")
  for (space in 0 until 3) {
    if (chance(75)) member("space $space", shown = chance(60))
    if (chance(40)) linkLibrary("space $space", "library ${random.nextInt(2)}")
    for (album in 0 until 3) if (chance(50)) {
      linkAlbum("space $space", "linked $album", shown = chance(60))
      if (chance(40)) hide("space $space", "linked $album")
    }
  }
  for (i in 0 until 40) {
    val name = "asset $i"
    asset(
      name, owner = owners.any(), at = "2024-01-0${1 + random.nextInt(3)}T12:00:0${random.nextInt(2)}Z", type = if (chance(40)) "video" else "image",
      visibility = if (chance(70)) "timeline" else listOf("archive", "hidden", "locked").any(), deleted = chance(15),
      stack = if (chance(40)) "stack ${random.nextInt(4)}" else null, library = if (chance(25)) "library ${random.nextInt(2)}" else null,
      favorite = chance(50),
    )
    if (chance(35)) inSpace("space ${random.nextInt(3)}", name)
    if (chance(35)) inAlbum("linked ${random.nextInt(3)}", name)
    if (chance(50)) remoteAlbum("album ${random.nextInt(3)}", name)
    if (chance(50)) city(name, listOf("Berlin", "Paris").any(), if (chance(80)) GeoPoint(random.nextInt(-9, 10) * 10.0, random.nextInt(-18, 19) * 10.0) else null)
    if (chance(50)) face("person ${random.nextInt(2)}", name)
  }
  for (i in 0 until 4) if (chance(80)) stack("stack $i", cover = if (chance(80)) "asset ${random.nextInt(40)}" else "never synced", owner = listOf(viewer, viewer, "peer").any())
}
