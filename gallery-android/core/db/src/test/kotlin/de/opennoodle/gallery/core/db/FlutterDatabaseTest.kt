package de.opennoodle.gallery.core.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.db.World.Companion.NOON
import de.opennoodle.gallery.core.db.World.Companion.millis
import de.opennoodle.gallery.core.db.World.Companion.sha1
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64

/** The reader of exported Flutter databases, against tables made from Drift's own description of its schema. */
class FlutterDatabaseTest {
  private val driver = BundledSQLiteDriver()

  private class Sample(val connection: SQLiteConnection) {
    fun run(sql: String) = connection.prepare(sql).use { it.step() }

    fun album(id: String, selection: Int) = run("INSERT INTO local_album_entity (id, name, updated_at, backup_selection, is_ios_shared_album) VALUES ('$id', '$id', '$NOON', $selection, 0)")

    fun asset(id: String, checksum: String?, at: String = NOON) {
      val hash = checksum?.let { "'${Base64.getEncoder().encodeToString(sha1(it))}'" }
      run(
        "INSERT INTO local_asset_entity (name, type, created_at, updated_at, id, checksum, is_favorite, orientation, playback_style) " +
          "VALUES ('$id.jpg', 1, '$NOON', '$at', '$id', $hash, 0, 0, 1)",
      )
    }
  }

  private fun sample(version: Int, fill: Sample.() -> Unit): String {
    val path = Files.createTempFile("flutter", ".sqlite").toString()
    val schema = Json.parseToJsonElement(File(System.getProperty("gallery.drift"), "drift_schema_v42.json").readText())
    val connection = driver.open(path)
    val sample = Sample(connection)
    for (entity in schema.jsonObject.getValue("entities").jsonArray) {
      val data = entity.jsonObject.getValue("data").jsonObject
      val table = data["name"]?.jsonPrimitive?.content ?: continue
      if (table !in setOf("local_asset_entity", "local_album_entity", "local_album_asset_entity")) continue
      val columns = data.getValue("columns").jsonArray.map { it.jsonObject }.map { column ->
        val name = column.getValue("name").jsonPrimitive.content
        val type = when (column.getValue("moor_type").jsonPrimitive.content) {
          "string" -> "TEXT"
          "double" -> "REAL"
          else -> "INTEGER"
        }
        "\"$name\" $type${if (column.getValue("nullable").jsonPrimitive.boolean) "" else " NOT NULL"}"
      }
      // The column v43 adds on the rolling branch.
      sample.run("CREATE TABLE $table (${(columns + listOfNotNull("unsupported INTEGER".takeIf { version == 43 && table == "local_asset_entity" })).joinToString()})")
    }
    sample.run("PRAGMA user_version = $version")
    sample.fill()
    connection.close()
    return path
  }

  private fun world(version: Int = 42, fill: Sample.() -> Unit, block: suspend World.(FlutterDatabase) -> Unit) = world {
    FlutterDatabase.open(driver, sample(version, fill)).use { block(it) }
  }

  @Test
  fun `checksums and choices of both schemas are read`() {
    for (version in listOf(42, 43)) world(version, {
      album("camera", 0)
      album("trip", 1)
      album("other", 2)
      asset("100", "a")
      asset("101", null)
    }) { flutter ->
      assertEquals(version, flutter.version)
      assertEquals(
        listOf("camera" to AlbumSelection.Selected, "other" to AlbumSelection.Excluded, "trip" to AlbumSelection.None),
        flutter.albums().map { it.bucketId to it.selection },
      )
      assertEquals(listOf(100L to true, 101L to false), flutter.assets().map { it.id to it.checksum.contentEquals(sha1("a")) })
      assertEquals(millis(NOON), flutter.assets()[0].modifiedAt)
    }
  }

  @Test
  fun `the same checksums and choices are equal, and what this app has beyond them is no difference`() = world(fill = {
    album("camera", 0)
    album("trip", 1)
    asset("100", "bytes of a")
    asset("101", null)
  }) { flutter ->
    album("camera", AlbumSelection.Selected)
    album("trip")
    file("a", "camera")
    file("b", "camera")
    file("c", "trip")
    val result = db.compare(flutter, session.account)
    assertEquals(listOf(1, 0, 0, 1, 0, 2), result.run { listOf(sameHash, changedSince, onlyFlutterHashed, onlyWeHashed, neitherHashed, choices) })
    assertEquals(listOf("c (102)"), result.onlyHere)
    assertTrue("$result", result.isEqual)
    assertTrue("$result", "$result".startsWith("EQUAL"))
  }

  @Test
  fun `every difference is one`() {
    fun differs(flutter: Sample.() -> Unit, what: (FlutterComparison) -> Any) = world(fill = flutter) { export ->
      album("camera", AlbumSelection.Selected)
      file("a", "camera")
      file("b", "camera", checksum = null)
      val result = db.compare(export, session.account)
      assertFalse("$result", result.isEqual)
      what(result)
    }
    val camera: Sample.() -> Unit = { album("camera", 0) }
    differs({ camera(); asset("100", "other bytes") }) { assertEquals(listOf("a (100)"), it.different) }
    differs({ camera(); asset("101", "hashed there") }) { assertEquals(1, it.onlyFlutterHashed) }
    differs({ camera(); asset("999", null) }) { assertEquals(listOf("999.jpg (999)"), it.onlyInFlutter) }
    differs({ album("camera", 2) }) { assertEquals(listOf("camera: Excluded there, Selected here"), it.otherChoices) }
    differs({ camera(); album("gone", 0) }) { assertEquals(listOf("gone: Selected there, None here"), it.otherChoices) }
  }

  @Test
  fun `a file that was edited since the export is not a difference`() = world(fill = {
    album("camera", 0)
    asset("100", "older bytes", at = "2023-01-01T00:00:00.000Z")
  }) { flutter ->
    album("camera", AlbumSelection.Selected)
    file("a", "camera")
    val result = db.compare(flutter, session.account)
    assertEquals(1 to true, result.changedSince to result.isEqual)
  }

  @Test
  fun `choices can be taken over, for this account`() = world(fill = {
    album("camera", 2)
    album("trip", 0)
    album("gone", 0)
  }) { flutter ->
    album("camera", AlbumSelection.Selected, camera = true)
    album("trip")
    db.takeChoices(flutter, session.account)
    assertEquals(listOf("gone: Selected there, None here"), db.compare(flutter, session.account).otherChoices)
    assertEquals(3, db.compare(flutter, session.account.copy(local = "elsewhere")).otherChoices.size)
  }

  @Test
  fun `an export of another schema is refused, and by name`() {
    val path = sample(50) { run("ALTER TABLE local_asset_entity RENAME COLUMN checksum TO sha1") }
    val failure = assertThrows(IllegalArgumentException::class.java) { FlutterDatabase.open(driver, path) }
    assertTrue(failure.message, "schema 50 has no [checksum] in local_asset_entity" in failure.message!!)
  }

  /** `./gradlew :core:db:test --tests '*FlutterDatabaseTest*' -Pflutter=export.sqlite -Pours=core.sqlite`, on copies. */
  @Test
  fun `real databases`() = runBlocking {
    val flutter = System.getProperty("gallery.flutter")
    assumeTrue(flutter != null)
    val db = CoreDatabase.open(driver, System.getProperty("gallery.ours"))
    val account = db.read {
      single("SELECT a.user_id, a.local FROM sync_state s JOIN account a ON a.id = s.account") {
        de.opennoodle.gallery.core.model.AccountKey(it.id(0), it.text(1))
      }
    }
    println(FlutterDatabase.open(driver, flutter).use { db.compare(it, account) })
    db.close()
  }
}
