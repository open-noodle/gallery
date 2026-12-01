package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.AccountKey
import java.time.ZoneId

// The vocabulary of World for what the timelines other than the main one read.

suspend fun World.remoteAlbum(name: String, vararg assets: String, order: String = "desc") = db.write {
  upsert(RemoteTable.RemoteAlbum, id(name), name, "", 0L, 0L, null, true, order)
  for (asset in assets) upsert(RemoteTable.RemoteAlbumAsset, id(name), id(asset))
}

suspend fun World.city(asset: String, city: String?) = db.write {
  upsert(
    RemoteTable.RemoteExif, id(asset), city, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
    null, null, null, null, null,
  )
}

private var faces = 0

suspend fun World.face(person: String, asset: String, visible: Boolean = true, deleted: Boolean = false) = db.write {
  upsert(
    RemoteTable.AssetFace, id("face ${faces++}"), id(asset), id(person), 100, 100, 1, 1, 2, 2, "machine-learning", visible,
    if (deleted) 1L else null,
  )
}

suspend fun World.index(scope: TimelineScope, account: AccountKey? = session.account, zone: ZoneId = this.zone): IndexSnapshot =
  db.read { indexQuery(scope, account, zone)!!.snapshot(this, 1) }

/** By name, in order. */
suspend fun World.shows(scope: TimelineScope, account: AccountKey? = session.account): List<String> = names(index(scope, account))

suspend fun World.names(snapshot: IndexSnapshot): List<String> {
  val remote = db.read { query("SELECT row_key, id FROM remote_asset") { it.long(0) to nameOf(it.id(1)) }.toMap() }
  return List(snapshot.size) { i -> snapshot.keyLow(i).let { remote[it] ?: runCatching { fileName(it) }.getOrDefault("gone") } }
}
