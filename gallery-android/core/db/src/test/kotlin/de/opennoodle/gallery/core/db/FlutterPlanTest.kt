package de.opennoodle.gallery.core.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.BackupCursor
import de.opennoodle.gallery.core.api.BackupSummary
import de.opennoodle.gallery.core.api.BackupWork
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.SplittableRandom

/**
 * The plan against the queries of `BackupRepository`, as Drift sends them to SQLite (fixtures/backup, recorded by
 * `mobile/test/gallery/native_fixtures/backup`), over many small random worlds in both schemas. Every difference is one of those
 * named here: types the server does not take (main uploads them in vain, rolling leaves them out as we do), files that cannot be
 * read, and files that are not here at the moment (Flutter's tables do not have those).
 */
class FlutterPlanTest {
  private val driver = BundledSQLiteDriver()
  private val queries = Json.parseToJsonElement(File(System.getProperty("gallery.fixtures"), "backup/flutter_queries.json").readText()).jsonObject

  private class Photo(
    val name: String, val album: String, val at: String, val checksum: String?, val extension: String, val available: Boolean, val unreadable: Boolean,
  ) {
    var row = 0L
  }

  private class Remote(val name: String, val owner: String, val checksum: String, val visibility: String, val deleted: Boolean, val library: String?)

  private class Case(val albums: Map<String, AlbumSelection>, val photos: List<Photo>, val remotes: List<Remote>, val types: Set<String>?)

  private fun random(seed: Long): Case {
    val random = SplittableRandom(seed)
    fun chance(percent: Int) = random.nextInt(100) < percent
    fun <T> List<T>.any() = this[random.nextInt(size)]
    val bytes = List(25) { "bytes $it" }
    val albums = List(5) { "album $it" }.associateWith { if (chance(60)) AlbumSelection.Selected else AlbumSelection.entries.any() }
    val odd = chance(50)
    val photos = List(random.nextInt(40)) { i ->
      val unreadable = odd && chance(5)
      Photo(
        "photo $i", albums.keys.toList().any(), "2024-01-0${1 + random.nextInt(9)}T12:00:0${random.nextInt(10)}Z",
        if (unreadable || chance(20)) null else bytes.any(), if (odd && chance(15)) ".tif" else ".jpg", !odd || chance(90), unreadable,
      )
    }
    val remotes = bytes.shuffled(kotlin.random.Random(seed)).take(random.nextInt(20)).mapIndexed { i, checksum ->
      Remote(
        "remote $i", listOf("viewer", "viewer", "partner").any(), checksum, listOf("timeline", "timeline", "archive", "hidden", "locked").any(), chance(15),
        if (chance(10)) "library" else null,
      )
    }
    return Case(albums, photos, remotes, if (odd) setOf(".jpg") else null)
  }

  private suspend fun World.fill(case: Case) {
    for ((name, selection) in case.albums) album(name, selection)
    for (remote in case.remotes) {
      asset(remote.name, remote.owner, checksum = remote.checksum, visibility = remote.visibility, deleted = remote.deleted, library = remote.library)
    }
    for (photo in case.photos) {
      photo.row = file(photo.name, photo.album, photo.at, photo.checksum, extension = photo.extension)
      db.write {
        if (!photo.available) execute("UPDATE device_asset SET available = 0 WHERE row_key = ?1", photo.row)
        if (photo.unreadable) execute("UPDATE device_asset SET state = 'unreadable' WHERE row_key = ?1", photo.row)
      }
    }
    db.write { acceptTypes(session.account, case.types) }
    completeSync()
  }

  /** The same in Flutter's tables. */
  private fun flutter(case: Case): SQLiteConnection = driver.open(":memory:").apply {
    fun run(sql: String, vararg args: Any?) = prepare(sql).use { s ->
      args.forEachIndexed { i, value -> if (value == null) s.bindNull(i + 1) else if (value is String) s.bindText(i + 1, value) else s.bindLong(i + 1, value as Long) }
      s.step()
    }
    for (table in queries.getValue("tables").jsonObject.values) run(table.jsonPrimitive.content)
    // What these tables point to is not looked at.
    run("PRAGMA foreign_keys = OFF")
    val selections = listOf(AlbumSelection.Selected, AlbumSelection.None, AlbumSelection.Excluded)
    for ((name, selection) in case.albums) run(
      "INSERT INTO local_album_entity (id, name, updated_at, backup_selection) VALUES (?1, ?1, '', ?2)", name, selections.indexOf(selection).toLong(),
    )
    for (photo in case.photos.filter { it.available }) {
      run("INSERT INTO local_asset_entity (id, name, type, created_at, updated_at, checksum) VALUES (?1, ?1, 1, ?2, ?2, ?3)", photo.name, photo.at, photo.checksum)
      run("INSERT INTO local_album_asset_entity (asset_id, album_id) VALUES (?1, ?2)", photo.name, photo.album)
    }
    for (remote in case.remotes) run(
      "INSERT INTO remote_asset_entity (id, name, type, owner_id, checksum, visibility, created_at, updated_at, is_favorite, deleted_at, library_id) " +
        "VALUES (?1, ?1, 1, ?2, ?3, 0, '', '', 0, ?4, ?5)",
      remote.name, remote.owner, remote.checksum, "now".takeIf { remote.deleted }, remote.library,
    )
  }

  private fun SQLiteConnection.ask(query: String): List<JsonObject> = queries.getValue(query).jsonObject.let { recorded ->
    prepare(recorded.getValue("sql").jsonPrimitive.content).use { s ->
      recorded.getValue("args").jsonArray.forEachIndexed { i, arg ->
        val number = arg.jsonPrimitive.longOrNull
        if (number != null) s.bindLong(i + 1, number) else s.bindText(i + 1, if (arg.jsonPrimitive.content == "USER") "viewer" else arg.jsonPrimitive.content)
      }
      buildList {
        while (s.step()) add(JsonObject((0 until s.getColumnCount()).associate { s.getColumnName(it) to kotlinx.serialization.json.JsonPrimitive(if (s.isNull(it)) null else s.getText(it)) }))
      }
    }
  }

  @Test
  fun `the plan is Flutter's, but for what is named`() {
    var planned = 0
    var differing = 0
    for (seed in 1L..200L) world {
      val case = random(seed)
      fill(case)
      val flutter = flutter(case)
      val byName = case.photos.associateBy { it.name }
      for ((query, hashedOnly) in listOf("getCandidates" to true, "getCandidatesUnhashed" to false)) {
        val theirs = flutter.ask(query).map { it.getValue("id").jsonPrimitive.content }
        val ours = ArrayList<String>()
        var cursor: BackupCursor? = null
        do {
          val page = db.read { backupWork(session, cursor, 7, hashedOnly) } as BackupWork.Page
          ours += page.items.map { fileName(it.row.low) }
          cursor = page.next
        } while (cursor != null)
        val left = theirs.filter { name -> byName.getValue(name).let { it.extension != ".tif" && !it.unreadable } }
        assertEquals("seed $seed $query", left.sorted(), ours.sorted())
        assertEquals("seed $seed: the newest first", ours.map { byName.getValue(it).at }.sortedDescending(), ours.map { byName.getValue(it).at })
        assertEquals("seed $seed: theirs too", left.map { byName.getValue(it).at }, ours.map { byName.getValue(it).at })
        planned += ours.size
        differing += theirs.size - left.size
      }
      val counts = (db.read { backupSummary(session) } as BackupSummary.Known).counts
      val theirs = flutter.ask("getAllCounts").single().mapValues { it.value.jsonPrimitive.content.toInt() }
      val unhashed = case.photos.count { it.available && it.unreadable && case.albums[it.album] == AlbumSelection.Selected && it.extension != ".tif" }
      val odd = case.photos.filter { it.available && it.extension == ".tif" && case.albums[it.album] == AlbumSelection.Selected }
      val ownedSums = case.remotes.filter { it.owner == "viewer" }.map { it.checksum }
      val unsupported = odd.count { it.checksum == null || it.checksum !in ownedSums }
      assertEquals("seed $seed", theirs.getValue("total_count"), counts.total + unsupported)
      assertEquals("seed $seed", theirs.getValue("remainder_count"), counts.waiting + counts.unreadable + unsupported)
      assertEquals("seed $seed", theirs.getValue("processing_count"), counts.hashing + unhashed + odd.count { it.checksum == null })
      assertEquals("seed $seed", unsupported, counts.unsupported)
      flutter.close()
    }
    // Worlds in which nothing is planned would agree about anything, and so would worlds without the differences.
    assertTrue("$planned planned", planned > 2_000)
    assertTrue("$differing differ", differing > 100)
  }
}
