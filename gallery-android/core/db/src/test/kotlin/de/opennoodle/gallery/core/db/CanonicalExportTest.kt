package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.util.Base64

/** Against fixtures/sync: the tables the Flutter app ended up with, written here and exported again, are the same tables. */
class CanonicalExportTest {
  private val fixtures = File(System.getProperty("gallery.fixtures"), "sync")

  /** Table names, columns and keys are the shared schema's. */
  @Test
  fun `the registry is the canonical schema`() {
    val file = fixtures.resolve("canonical-schema.json")
    assumeTrue("the fixtures are not on this branch yet", file.exists())
    val tables = Json.parseToJsonElement(file.readText()).jsonObject["tables"]!!.jsonObject - "settings"
    assertEquals(tables.keys, RemoteTable.entries.map { it.table }.toSet())
    for (table in RemoteTable.entries) {
      val expected = tables.getValue(table.table).jsonObject
      fun names(key: String) = expected[key]!!.jsonArray.map { it.jsonPrimitive.content }
      assertEquals(table.table, names("columns").toSet(), table.columns.mapNotNull { it.canonical }.toSet())
      assertEquals(table.table, names("primaryKey").toSet(), table.key.toSet())
    }
  }

  @Test
  fun `every recorded snapshot survives a round trip`() {
    assumeTrue("the fixtures are not on this branch yet", fixtures.exists())
    val scenarios = fixtures.listFiles()!!.map { it.resolve("scenario.json") }.filter { it.exists() }
    var rows = 0
    for (file in scenarios) {
      val syncs = Json.parseToJsonElement(file.readText()).jsonObject["syncs"]?.jsonArray ?: continue
      for (sync in syncs) {
        val expected = (sync.jsonObject["expected"]?.jsonObject?.get("tables") as? JsonObject ?: continue)
          .mapValues { (_, table) -> table.jsonObject["rows"]!!.jsonArray.map { it.jsonObject } }
          .filterValues { it.isNotEmpty() }
        world {
          for ((name, list) in expected) for (row in list) write(RemoteTable.entries.single { it.table == name }, row)
          val exported = db.read { canonicalExport(::nameOf, ::text) }
          assertEquals(file.parentFile.name, expected.keys, exported.keys)
          for ((name, list) in expected) {
            assertEquals("${file.parentFile.name} $name", list, exported.getValue(name).map { row -> JsonObject(row.mapValues { json(it.value) }) }.map { reorder(it, list[0]) })
            rows += list.size
          }
        }
      }
    }
    assertEquals("recorded rows were compared", true, rows > 300)
  }

  /** Servers send base64. Some recorded checksums are plain words: stored after a zero byte, to be named again. */
  private fun bytes(text: String) = runCatching { Base64.getDecoder().decode(text) }.getOrElse { byteArrayOf(0) + text.toByteArray() }

  private fun text(bytes: ByteArray) =
    if (bytes[0] == 0.toByte()) String(bytes, 1, bytes.size - 1) else Base64.getEncoder().encodeToString(bytes)

  private fun reorder(row: JsonObject, like: JsonObject) = JsonObject(like.keys.associateWith { row.getValue(it) })

  private fun json(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is Boolean -> JsonPrimitive(value)
    is Number -> JsonPrimitive(value)
    is RawJson -> Json.parseToJsonElement(value.text)
    else -> JsonPrimitive(value.toString())
  }

  private suspend fun World.write(table: RemoteTable, row: JsonObject) {
    fun text(name: String) = row[name]?.jsonPrimitive?.takeIf { it !is JsonNull }?.content
    if (table == RemoteTable.RemoteAsset) {
      db.write {
        upsertAssets(
          listOf(
            RemoteAssetRow(
              id(text("id")!!), id(text("owner_id")!!), bytes(text("checksum")!!), text("name")!!, text("type")!!,
              text("visibility")!!, text("created_at")!!.toLong(), text("updated_at")!!.toLong(), text("uploaded_at")?.toLong(),
              text("local_date_time")?.toLong(), text("deleted_at")?.toLong(), text("width")?.toInt(), text("height")?.toInt(),
              text("duration_ms")?.toLong(), text("is_favorite").toBoolean(), text("is_edited").toBoolean(),
              text("live_photo_video_id")?.let(::id), text("stack_id")?.let(::id), text("library_id")?.let(::id),
              text("thumb_hash")?.let(::bytes),
            ),
          ),
          id(viewer), 0, zone,
        )
      }
      return
    }
    val values = table.columns.map { column ->
      val value = row[column.canonical] ?: return@map null
      if (value is JsonNull) null else when (column.kind) {
        Kind.Id -> id(value.jsonPrimitive.content)
        Kind.Text -> value.jsonPrimitive.content
        Kind.Enum ->
          if (table == RemoteTable.SharedSpaceAlbum && column.canonical == "order") (if (value.jsonPrimitive.longOrNull == 0L) "asc" else "desc")
          else value.jsonPrimitive.content
        Kind.Json -> value.toString()
        Kind.Int, Kind.Time -> value.jsonPrimitive.longOrNull
        Kind.Real -> value.jsonPrimitive.doubleOrNull
        Kind.Bool -> value.jsonPrimitive.booleanOrNull
        Kind.Day -> LocalDate.parse(value.jsonPrimitive.content).toEpochDay()
        Kind.Bytes -> bytes(value.jsonPrimitive.content)
      }
    }
    db.write { upsert(table, *values.toTypedArray()) }
  }

  // Without the fixtures

  @Test
  fun `values are printed as the mapping says, rows sorted by their key`() = world {
    db.write {
      upsert(RemoteTable.SharedSpaceMember, id("b"), id("viewer"), "owner", 1_700_000_000_123, true)
      upsert(RemoteTable.SharedSpaceMember, id("a"), id("viewer"), "viewer", 0L, false)
      upsert(RemoteTable.UserMetadata, id("viewer"), "preferences", """{"tags":{"enabled":true}}""")
      upsert(RemoteTable.Memory, id("m"), 0L, null, id("viewer"), "onThisDay", """{"year":2019}""", true, 1L, null, null, null)
      upsert(RemoteTable.SharedSpaceAlbum, id("asc"), "x", null, null, 0L, 0L, true, "asc")
      upsert(RemoteTable.SharedSpaceAlbum, id("desc"), "x", null, null, 0L, 0L, true, "desc")
      upsert(RemoteTable.RemoteAlbum, id("album"), "x", "", 0L, 0L, null, true, false, "desc")
    }
    asset("asset", at = "2024-01-01T23:30:00Z", local = "2024-01-02T00:30:00Z", thumbHash = byteArrayOf(1, 2, 3))
    val export = db.read { canonicalExport(::nameOf) }
    assertEquals(
      setOf("shared_space_member", "user_metadata", "memory", "shared_space_album", "remote_album", "remote_asset"), export.keys,
    )
    assertEquals(
      listOf(
        mapOf("space_id" to "a", "user_id" to "viewer", "role" to "viewer", "joined_at" to 0L, "show_in_timeline" to false),
        mapOf("space_id" to "b", "user_id" to "viewer", "role" to "owner", "joined_at" to 1_700_000_000_123, "show_in_timeline" to true),
      ),
      export["shared_space_member"],
    )
    assertEquals(RawJson("""{"tags":{"enabled":true}}"""), export["user_metadata"]!!.single()["value"])
    assertEquals(listOf("asc" to 0L, "desc" to 1L), export["shared_space_album"]!!.map { it["id"] to it["order"] })
    assertEquals("desc", export["remote_album"]!!.single()["order"])
    val asset = export["remote_asset"]!!.single()
    assertEquals("2024-01-02", asset["group_date"])
    assertEquals(Base64.getEncoder().encodeToString(World.sha1("bytes of asset")), asset["checksum"])
    assertEquals("AQID", asset["thumb_hash"])
    assertEquals(null, asset["stack_id"])
    assertEquals(emptySet<String>(), asset.keys intersect setOf("row_key", "color", "mark", "tile", "group_day"))
  }

  @Test
  fun `ids are UUIDs unless the caller names them otherwise`() = world {
    db.write { upsert(RemoteTable.Partner, RemoteId(1, 2), RemoteId(3, 4), true) }
    assertEquals("00000000-0000-0001-0000-000000000002", db.read { canonicalExport() }["partner"]!!.single()["shared_by_id"])
  }
}
