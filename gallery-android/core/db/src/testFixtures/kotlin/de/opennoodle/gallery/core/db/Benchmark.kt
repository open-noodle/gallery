package de.opennoodle.gallery.core.db

import androidx.sqlite.SQLiteDriver
import de.opennoodle.gallery.core.api.BackupCursor
import de.opennoodle.gallery.core.api.BackupWork
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.api.SnapshotDiff
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.anchorAt
import de.opennoodle.gallery.core.api.positionOf
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.io.File

/** The numbers of specs/research/2026-12-01-native-android-database-spike.md, the same on a JVM and on a device. */
class Benchmark(private val driver: SQLiteDriver, private val dir: File, private val report: (String) -> Unit) {
  private val seed = Seed()
  private val file = File(dir, "bench.sqlite")

  suspend fun run() {
    if (!file.exists()) fill()
    report("size ${file.length() / 1_000_000} MB")
    coldStart()
    val db = open()
    timelines(db)
    scopes(db)
    following(db)
    backup(db)
    changes(db)
    writes(db)
    reset(db)
    db.close()
  }

  private suspend fun open() = CoreDatabase.open(driver, file.path)

  private suspend fun fill() {
    val start = System.nanoTime()
    val db = open()
    seed.fill(db)
    db.close()
    report("fill ${ms(start)} ms")
  }

  private suspend fun coldStart() {
    val start = System.nanoTime()
    val db = open()
    val opened = System.nanoTime()
    val size = db.read { MainTimeline(seed.account).snapshot(this, 1) }.size
    report("cold: open ${(opened - start) / 1_000_000} ms, first snapshot of $size ${ms(opened)} ms")
    db.close()
  }

  private suspend fun timelines(db: CoreDatabase) {
    for (view in LibraryView.entries) measure("snapshot $view", 10) { db.read { MainTimeline(seed.account, view).snapshot(this, 1) } }
    // What SQLite alone takes: the rows are stepped over and two columns read.
    for (sql in MainTimeline(seed.account).statements) {
      val args = if ("?2" in sql) arrayOf<Any?>(seed.viewer, 1L) else arrayOf<Any?>(seed.viewer)
      measure("only ${sql.lineSequence().take(2).joinToString(" ").take(60)}", 5) { db.read { query(sql, *args) { it.long(0) + it.long(1) } } }
    }
    val snapshot = db.read { MainTimeline(seed.account).snapshot(this, 1) }
    for (count in listOf(1, 100, 500)) {
      val rows = List(count) { snapshot.keyLow(it * (snapshot.size / count)) }.toSet()
      measure("patch $count tiles", 20) { db.read { MainTimeline(seed.account).retiled(this, snapshot, rows, 2) } }
    }
  }

  private suspend fun scopes(db: CoreDatabase) {
    val (album, space, spaceAlbum) = db.read {
      fun largest(table: String, column: String) = single("SELECT $column FROM $table GROUP BY $column ORDER BY count(*) DESC LIMIT 1") { it.id(0) }!!
      Triple(largest("remote_album_asset", "album_id"), largest("shared_space_asset", "space_id"), largest("shared_space_album_asset", "album_id"))
    }
    val named = db.read { query("SELECT id FROM remote_asset LIMIT 500") { it.id(0) } }
    for (scope in listOf(
      TimelineScope.Favorites, TimelineScope.Archive, TimelineScope.Trash, TimelineScope.Videos, TimelineScope.RecentlyAdded,
      TimelineScope.RecentlyTaken, TimelineScope.Partner(seed.partner), TimelineScope.Album(album), TimelineScope.Space(space),
      TimelineScope.SpaceAlbum(space, spaceAlbum), TimelineScope.Place("Berlin"), TimelineScope.RemoteAssets(named),
      TimelineScope.DeviceAlbum("external_primary", "bucket-0"),
    )) {
      val query = indexQuery(scope, seed.account, seed.zone)!!
      val size = db.read { query.snapshot(this, 1) }.size
      measure("${scope::class.simpleName} of $size", 5) { db.read { query.snapshot(this, 1) } }
    }
  }

  /** What a screen does with a new snapshot, beside drawing it. */
  private suspend fun following(db: CoreDatabase) {
    val snapshot = db.read { MainTimeline(seed.account).snapshot(this, 1) }
    val later = db.read { MainTimeline(seed.account, LibraryView.Personal).snapshot(this, 2) }
    val keys = { count: Int -> List(count) { snapshot.key(it * (snapshot.size / count)) } }
    for (count in listOf(100, 1_000, 3_000)) measure("details of $count", 10) { db.read { assetDetails(keys(count), seed.account) } }
    val anchor = snapshot.anchorAt(snapshot.size / 2, 0)
    measure("anchor kept", 20) { later.positionOf(anchor, snapshot) }
    measure("anchor gone, unknown", 20) { later.positionOf(anchor.copy(row = RowKey(0, Long.MAX_VALUE)), snapshot) }
    measure("diff of ${snapshot.size} and ${later.size}", 10) { SnapshotDiff.between(snapshot, later) }
  }

  private suspend fun backup(db: CoreDatabase) {
    measure("backup counts", 10) { db.read { backupSummary(seed.session) } }
    measure("backup first page of 500", 10) { db.read { backupWork(seed.session, null, 500) } }
    measure("backup all pages of 500", 5) {
      var cursor: BackupCursor? = null
      do cursor = (db.read { backupWork(seed.session, cursor, 500, hashedOnly = false) } as BackupWork.Page).next while (cursor != null)
    }
  }

  private suspend fun changes(db: CoreDatabase) = coroutineScope {
    val asset = db.read { single("SELECT id FROM remote_asset LIMIT 1") { it.id(0) } }!!
    var flag = false
    measure("write one favorite, nobody watching", 30) { db.write { setFavorite(asset, !flag) }.also { flag = !flag } }
    // The flow runs no query of its own here: this is what noticing costs.
    val heard = Channel<Unit>(Channel.UNLIMITED)
    val watcher = launch(Dispatchers.Default) { db.observe(MainTimeline(seed.account).statements) { }.collect { heard.send(Unit) } }
    heard.receive()
    measure("write one favorite until a watcher has read", 30) {
      db.write { setFavorite(asset, !flag) }.also { flag = !flag }
      heard.receive()
    }
    watcher.cancelAndJoin()
    measure("tables of the timeline, first time", 1) { db.read { MainTimeline(seed.account).statements.map { tables(it) } } }
  }

  private suspend fun writes(db: CoreDatabase) {
    val rows = db.read {
      query("SELECT id, owner_id, checksum, name, type, visibility, created_at, updated_at, thumb_hash FROM remote_asset LIMIT 5000") {
        RemoteAssetRow(
          it.id(0), it.id(1), it.blob(2), it.text(3), it.text(4), it.text(5), it.long(6), it.long(7), it.long(6), it.long(6),
          thumbHash = it.blobOrNull(8),
        )
      }
    }
    measure("upsert 5000 assets again", 5) { db.write { upsertAssets(rows, seed.viewer, 0, seed.zone) } }
    var fresh = 0L
    measure("insert 5000 new assets", 5) {
      val new = rows.map { row -> row.copy(id = RemoteId(0x2222_2222_2222_4222, ++fresh), checksum = ByteArray(20) { (fresh shr (it % 8 * 8)).toByte() }) }
      db.write { upsertAssets(new, seed.viewer, 0, seed.zone) }
    }
    measure("insert 5000 album links", 5) {
      val album = RemoteId(0x3333_3333_3333_4333, ++fresh)
      db.write { for (row in rows) upsert(RemoteTable.RemoteAlbumAsset, album, row.id) }
    }
    coroutineScope {
      val writing = async(Dispatchers.Default) { repeat(5) { db.write { upsertAssets(rows, seed.viewer, 0, seed.zone) } } }
      measure("snapshot while writing", 3) { db.read { MainTimeline(seed.account).snapshot(this, 1) } }
      writing.await()
    }
  }

  private suspend fun reset(db: CoreDatabase) {
    measure("begin a reset", 1) { db.write { beginReset() } }
    db.write { for (table in RemoteTable.entries) execute("UPDATE ${table.table} SET mark = (SELECT mark FROM sync_state)") }
    measure("sweep when everything came back", 1) { db.write { completeSync(seed.session, 1).also { check(it == 0) } } }
    db.write { beginReset() }
    measure("sweep when nothing came back", 1) { db.write { completeSync(seed.session, 1).also { check(it > 400_000) } } }
    measure("snapshot of the device alone", 3) { db.read { MainTimeline(seed.account).snapshot(this, 1) } }
  }

  private suspend fun measure(name: String, times: Int, block: suspend () -> Any?) {
    val runs = List(times) {
      val start = System.nanoTime()
      block()
      (System.nanoTime() - start) / 10_000 / 100.0
    }
    val sorted = runs.sorted()
    report("$name: first ${runs.first()}, median ${sorted[sorted.size / 2]}, worst ${sorted.last()} ms ($times runs)")
  }

  private fun ms(start: Long) = (System.nanoTime() - start) / 1_000_000
}
