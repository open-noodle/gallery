package de.opennoodle.gallery.core.db

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.deleteIfExists

/** Schema as text, whitespace and order aside: what "the same database" means here. */
internal fun Sql.schema(): List<String> =
  query("SELECT type || ' ' || name || ': ' || coalesce(sql, '') FROM sqlite_schema ORDER BY type, name") {
    it.text(0).replace(Regex("--[^\n]*"), "").replace(Regex("\\s+"), " ").trim()
  }

class SchemaTest {
  private fun <T> file(block: suspend (String) -> T): T = runBlocking {
    val path: Path = Files.createTempFile("schema", ".db")
    try {
      block(path.toString())
    } finally {
      for (suffix in listOf("", "-wal", "-shm")) Path.of("$path$suffix").deleteIfExists()
    }
  }

  private fun sql(path: String) = Sql(BundledSQLiteDriver().open(path))

  // Migrations

  /** A frozen copy of every version that has shipped, next to the scripts that make it. */
  private fun snapshot(version: Int): String? = javaClass.getResource("frozen/$version.txt")?.readText()

  @Test
  fun `every version still builds what it built when it shipped`() {
    for (version in 1..Migrations.Core.latest) file { path ->
      val sql = sql(path)
      Migrations.Core.run(sql, upTo = version)
      val frozen = checkNotNull(snapshot(version)) {
        "no test resource frozen/$version.txt; it is:\n" + sql.schema().joinToString("\n")
      }
      assertEquals(frozen.trim().lines(), sql.schema())
      sql.close()
    }
  }

  @Test
  fun `a database of any version that shipped migrates to the same one a fresh install has`() =
    harness(Migrations.Core, ::snapshot)

  @Test
  fun `version 2 knows what was complete in version 1, and what was not`() {
    for ((state, complete) in mapOf("resetting = 0, completed_at = 5" to true, "resetting = 1, completed_at = 5" to false, "resetting = 0" to false)) file { path ->
      val sql = sql(path)
      Migrations.Core.run(sql, upTo = 1)
      sql.execute("UPDATE sync_state SET mark = 3, $state")
      Migrations.Core.run(sql)
      assertEquals(state, complete, sql.long("SELECT coalesce(completed_mark = mark, 0) FROM sync_state") == 1L)
      sql.close()
    }
  }

  @Test
  fun `version 3 keeps the device rows, choices and hashes of version 2`() = file { path ->
    val sql = sql(path)
    Migrations.Core.run(sql, upTo = 2)
    sql.execute("INSERT INTO account VALUES (1, x'00', 'here')")
    sql.execute("INSERT INTO device_album VALUES (1, 'external_primary', 'b', 'Camera', 1, 5)")
    sql.execute("INSERT INTO device_album_choice VALUES (1, 'external_primary', 'b', 'selected')")
    sql.execute(
      "INSERT INTO device_asset (row_key, volume, store_version, media_id, album_key, name, extension, type, playback_style, size, " +
        "modified_at, generation, created_at, orientation, is_favorite, state, checksum, group_day, color) " +
        "VALUES (7, 'external_primary', 'v', 1, 1, 'a.jpg', '.jpg', 'image', 'image', 10, 5, 1, 5, 0, 0, 'hashed', x'01', 0, 0)",
    )
    Migrations.Core.run(sql)
    assertEquals(listOf(Triple(7L, "hashed", 1L)), sql.query("SELECT row_key, state, available FROM device_asset") { Triple(it.long(0), it.text(1), it.long(2)) })
    assertEquals(1L, sql.long("SELECT count(*) FROM device_album_choice"))
    sql.close()
  }

  @Test
  fun `version 6 gives the photos already here their shapes, and the timeline reads them from its indexes`() = file { path ->
    val sql = sql(path)
    Migrations.Core.run(sql, upTo = 5)
    sql.execute("INSERT INTO account VALUES (1, x'00', 'here')")
    sql.execute("INSERT INTO device_album VALUES (1, 'external_primary', 'b', 'Camera', 1, 5)")
    sql.execute(
      "INSERT INTO device_asset (row_key, volume, store_version, media_id, album_key, name, extension, type, playback_style, size, " +
        "modified_at, generation, created_at, width, height, orientation, is_favorite, state, checksum, group_day, color) " +
        "VALUES (7, 'external_primary', 'v', 1, 1, 'a.jpg', '.jpg', 'image', 'image', 10, 5, 1, 9, 3000, 4000, 90, 0, 'pending', NULL, 2, 0)",
    )
    for ((row, size) in listOf(8L to "4000, 3000", 9L to "NULL, 3000")) sql.execute(
      "INSERT INTO remote_asset (row_key, id, owner_id, checksum, name, type, visibility, created_at, updated_at, is_favorite, " +
        "is_edited, width, height, group_day, color, mark) VALUES ($row, x'0$row', x'00', x'0$row', 'n', 'image', 'timeline', $row, 0, 0, 0, $size, 1, 0, 1)",
    )
    Migrations.Core.run(sql)
    assertEquals(listOf(5461L, 3072L, 0L), sql.query("SELECT shape FROM (SELECT row_key, shape FROM device_asset UNION ALL SELECT row_key, shape FROM remote_asset) ORDER BY row_key") { it.long(0) })
    val snapshot = MainTimeline(null).snapshot(sql, 1)
    assertEquals(listOf(7L), List(snapshot.size) { snapshot.keyLow(it) })
    assertEquals(listOf<Short>(5461), snapshot.shapes?.toList())
    sql.close()
  }

  @Test
  fun `version 11 keeps the photos on screen and asks for all of them once more, for their stars`() = file { path ->
    val sql = sql(path)
    Migrations.Core.run(sql, upTo = 10)
    sql.execute("INSERT INTO account VALUES (1, x'00', 'here')")
    sql.execute("UPDATE sync_state SET account = 1, mark = 3, resetting = 0, completed_at = 5, completed_mark = 3")
    sql.execute("INSERT INTO sync_ack (type, ack, sent) VALUES ('AssetV2', 'AssetV2|1', 1)")
    sql.execute(
      "INSERT INTO remote_asset (row_key, id, owner_id, checksum, name, type, visibility, created_at, updated_at, is_favorite, " +
        "is_edited, width, height, group_day, color, mark) VALUES (7, x'07', x'00', x'07', 'n', 'video', 'timeline', 9, 0, 1, 0, 4, 3, 19000, 0x123456, 3)",
    )
    Migrations.Core.run(sql)
    val snapshot = MainTimeline(null).snapshot(sql, 1)
    assertEquals(0, snapshot.size)
    val tile = sql.long("SELECT tile FROM remote_asset")
    assertEquals(Triple(19000L, 0xff123456.toInt(), 1 or 4 or 32), Triple(tile shr 40, tile.color(), tile.flags()))
    assertEquals(4L to 1L, sql.long("SELECT mark FROM sync_state") to sql.long("SELECT resetting FROM sync_state"))
    assertEquals(0L, sql.long("SELECT count(*) FROM sync_ack"))
    sql.close()
  }

  /** Builds version N from its frozen copy, not from the scripts, then migrates and compares. */
  private fun harness(migrations: Migrations, snapshot: (Int) -> String?) {
    val fresh = file { path -> sql(path).let { sql -> migrations.run(sql); sql.schema().also { sql.close() } } }
    for (version in 1..migrations.latest) file { path ->
      val sql = sql(path)
      snapshot(version)!!.trim().lines().filterNot { it.endsWith(":") }.map { it.substringAfter(": ") }
        .sortedBy { if (it.startsWith("CREATE TABLE")) 0 else 1 }.forEach { sql.execute(it) }
      sql.execute("PRAGMA user_version = $version")
      migrations.run(sql)
      assertEquals("from version $version", fresh, sql.schema())
      assertEquals(migrations.latest.toLong(), sql.long("PRAGMA user_version"))
      sql.close()
    }
  }

  private val v1 = { "CREATE TABLE a (x INTEGER);\nINSERT INTO a VALUES (7);" }
  private val v2 = { "ALTER TABLE a ADD COLUMN y TEXT;\nUPDATE a SET y = 'semi;colon'; -- comment; with one" }

  @Test
  fun `the harness passes a right migration and fails a wrong snapshot and a wrong migration`() {
    val one = "table a: CREATE TABLE a (x INTEGER)"
    val two = "table a: CREATE TABLE a (x INTEGER, y TEXT)"
    harness(Migrations(listOf(v1, v2))) { if (it == 1) one else two }
    assertThrows(AssertionError::class.java) { harness(Migrations(listOf(v1, v2))) { if (it == 1) "table a: CREATE TABLE a (z TEXT)" else two } }
    assertThrows(AssertionError::class.java) { harness(Migrations(listOf(v1, v2))) { if (it == 1) one else "$two\nindex i: CREATE INDEX i ON a (x)" } }
  }

  @Test
  fun `only what has not run runs, data stays, and a script that fails leaves the version before it`() = file { path ->
    val sql = sql(path)
    Migrations(listOf(v1)).run(sql)
    Migrations(listOf(v1, v2)).run(sql)
    assertEquals(listOf(7L to "semi;colon"), sql.query("SELECT x, y FROM a") { it.long(0) to it.text(1) })
    val broken = Migrations(listOf(v1, v2, { "CREATE TABLE b (x);\nINSERT INTO nowhere VALUES (1);" }))
    assertThrows(androidx.sqlite.SQLiteException::class.java) { runBlocking { broken.run(sql) } }
    assertEquals(2L, sql.long("PRAGMA user_version"))
    assertEquals(0L, sql.long("SELECT count(*) FROM sqlite_schema WHERE name = 'b'"))
    sql.close()
  }

  /** The check is part of the step: one that left a dangling reference is not run, however often the app starts. */
  @Test
  fun `a script that leaves a dangling reference fails on every open and leaves the version before it`() = file { path ->
    val dangling = { "CREATE TABLE p (id INTEGER PRIMARY KEY);\nCREATE TABLE c (p INTEGER REFERENCES p (id));\nINSERT INTO c VALUES (9);" }
    val migrations = Migrations(listOf(v1, v2, dangling))
    repeat(2) {
      val sql = sql(path)
      assertThrows(IllegalStateException::class.java) { runBlocking { migrations.run(sql) } }
      assertEquals(2L, sql.long("PRAGMA user_version"))
      assertEquals(0L, sql.long("SELECT count(*) FROM sqlite_schema WHERE name = 'c'"))
      sql.close()
    }
  }

  @Test
  fun `a newer database is refused and left alone`() = file { path ->
    val sql = sql(path)
    Migrations(listOf(v1, v2)).run(sql)
    val failure = assertThrows(NewerDatabaseException::class.java) { runBlocking { Migrations(listOf(v1)).run(sql) } }
    assertEquals(Pair(2, 1), Pair(failure.found, failure.known))
    assertEquals(1L, sql.long("SELECT count(*) FROM a"))
    sql.close()
  }

  @Test
  fun `statements end at their semicolon`() {
    assertEquals(
      listOf("CREATE TABLE a (x)", "CREATE TRIGGER t AFTER INSERT ON a BEGIN\n  DELETE FROM a;\nEND", "SELECT 1"),
      Migrations.statements("-- head\nCREATE TABLE a (x); -- tail;\n\nCREATE TRIGGER t AFTER INSERT ON a BEGIN\n  DELETE FROM a;\nEND;\nSELECT 1;"),
    )
    assertThrows(IllegalArgumentException::class.java) { Migrations.statements("SELECT 1") }
  }

  // The schema itself

  @Test
  fun `RemoteTable is the schema`() = world {
    val remote = db.read {
      query("SELECT name FROM sqlite_schema WHERE type = 'table' AND sql LIKE '%mark INTEGER NOT NULL%' AND name <> 'sync_state'") { it.text(0) }
    }
    assertEquals(RemoteTable.entries.map { it.table }.sorted(), remote.sorted())
    for (table in RemoteTable.entries) {
      val columns = db.read {
        query("SELECT name, type, \"notnull\", pk FROM pragma_table_info('${table.table}')") {
          listOf(it.text(0), it.text(1), it.long(2) == 0L, it.long(3))
        }
      }
      assertEquals(table.table, columns.map { it[0] }.toSet(), table.columns.map { it.name }.toSet() + "mark")
      for (column in table.columns) {
        val (_, type, nullable) = columns.first { it[0] == column.name }
        val expected = when (column.kind) {
          Kind.Id, Kind.Bytes -> "BLOB"
          Kind.Text, Kind.Enum, Kind.Json -> "TEXT"
          Kind.Real -> "REAL"
          Kind.Int, Kind.Bool, Kind.Time, Kind.Day -> "INTEGER"
        }
        assertEquals("${table.table}.${column.name}", expected, type)
        assertEquals("${table.table}.${column.name}", column.nullable, nullable == true && column.name != "row_key")
      }
      val key = columns.filter { it[3] as Long > 0 }.sortedBy { it[3] as Long }.map { it[0] }
      // remote_asset is keyed by row_key inside; its id is unique.
      assertEquals(table.table, if (table == RemoteTable.RemoteAsset) listOf("row_key") else table.key, key)
    }
  }

  @Test
  fun `remote tables have no foreign keys and no remote table is referenced`() = world {
    val references = db.read {
      query("SELECT m.name, f.\"table\" FROM sqlite_schema m JOIN pragma_foreign_key_list(m.name) f WHERE m.type = 'table'") { it.text(0) to it.text(1) }
    }
    val remote = RemoteTable.entries.map { it.table }.toSet()
    assertEquals(emptyList<Any>(), references.filter { it.first in remote || it.second in remote })
    assertTrue(references.isNotEmpty())
  }

  @Test
  fun `every table is strict`() = world {
    assertEquals(
      emptyList<String>(), db.read { query("SELECT name FROM pragma_table_list WHERE schema = 'main' AND type = 'table' AND strict = 0 AND name NOT LIKE 'sqlite_%'") { it.text(0) } },
    )
  }

  @Test
  fun `the connection is what it claims to be`() = world {
    assertEquals("wal", db.read { single("PRAGMA journal_mode") { it.text(0) } })
    assertEquals(1L, db.write { long("PRAGMA foreign_keys") })
    assertEquals(2L, db.write { long("PRAGMA synchronous") })
    // What the app bundles. A new version of the library is a new SQLite: look at the spike's list before raising it.
    assertEquals("3.50.1", db.read { single("SELECT sqlite_version()") { it.text(0) } })
  }

  @Test
  fun `an asset's bytes are unique per owner, and per owner and library`() = world {
    suspend fun insert(row: Long, name: String, owner: String, library: String?) = db.write {
      execute(
        "INSERT INTO remote_asset (row_key, id, owner_id, checksum, name, type, visibility, created_at, updated_at, is_favorite, " +
          "is_edited, library_id, group_day, color, mark) VALUES (?1, ?2, ?3, x'01', 'n', 'image', 'timeline', 0, 0, 0, 0, ?4, 0, 0, 1)",
        row, id(name), id(owner), library?.let(::id),
      )
    }
    insert(1, "a", "me", null)
    insert(2, "b", "me", "library")
    insert(3, "c", "me", "other library")
    insert(4, "d", "you", null)
    for (library in listOf(null, "library")) {
      assertThrows(androidx.sqlite.SQLiteException::class.java) { runBlocking { insert(5, "e", "me", library) } }
    }
  }
}
