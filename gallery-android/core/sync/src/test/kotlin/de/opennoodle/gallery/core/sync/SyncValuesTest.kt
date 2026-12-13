package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.data
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.id
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.ZoneId

/** What a value becomes: known ones, missing ones and those of a later server. */
class SyncValuesTest {
  @get:Rule val folder = TemporaryFolder()

  private fun stored(type: SyncEntity, table: String, vararg data: JsonObject): List<JsonObject> = runBlocking {
    folder.delete()
    folder.create()
    SyncServerModel().start().use { server ->
      Rig(folder.root, server.address, RemoteId.parse(server.userId)!!).use { rig ->
        rig.db.write { write(data.map { type.read(Payload(it)) }, Viewer(rig.session.account.userId, 1_000, ZoneId.of("UTC"))) }
        (rig.tables({ it.toString() })[table] as? JsonArray).orEmpty().map { it.jsonObject }
      }
    }
  }

  private fun JsonObject.value(name: String) = (getValue(name) as JsonPrimitive).content

  private fun each(type: SyncEntity, table: String, column: String, field: String, base: JsonObject, expected: Map<Any?, String>) {
    for ((sent, kept) in expected) {
      val value = if (sent == MISSING) JsonObject(base - field) else JsonObject(base + data(field to sent))
      assertEquals("$type $field $sent", kept, stored(type, table, value).single().value(column))
    }
  }

  @Test
  fun `kinds, visibilities and the rest of an asset`() {
    val base = asset("a")
    each(SyncEntity.AssetV2, "remote_asset", "type", "type", base, mapOf("IMAGE" to "image", "VIDEO" to "video", "AUDIO" to "audio", "OTHER" to "other", "SPLAT" to "other", MISSING to "other"))
    // Unknown may be private.
    each(
      SyncEntity.AssetV2, "remote_asset", "visibility", "visibility", base,
      mapOf("timeline" to "timeline", "archive" to "archive", "hidden" to "hidden", "locked" to "locked", "vault" to "hidden", MISSING to "timeline"),
    )
    each(SyncEntity.AssetV1, "remote_asset", "duration_ms", "duration", base, mapOf("0:00:12.345000" to "12345", null to "0", "soon" to "0"))
    each(SyncEntity.AssetV2, "remote_asset", "duration_ms", "duration", base, mapOf(12_345 to "12345", null to "null", "x" to "null"))
  }

  @Test
  fun `an asset without its bytes still shows`() {
    val rows = stored(SyncEntity.AssetV2, "remote_asset", JsonObject(asset("a") - "checksum"), JsonObject(asset("b") + data("checksum" to "***")))
    assertEquals(2, rows.size)
  }

  @Test
  fun `an asset without dates is from now, and stays there`() {
    val undated = JsonObject(asset("a") + data("fileCreatedAt" to null, "fileModifiedAt" to null, "localDateTime" to null))
    val row = stored(SyncEntity.AssetV2, "remote_asset", undated).single()
    assertEquals(listOf("1000", "1970-01-01"), listOf(row.value("created_at"), row.value("group_date")))
    // One that had dates keeps them.
    val dated = stored(SyncEntity.AssetV2, "remote_asset", asset("a"), undated).single()
    assertEquals("2024-01-01", dated.value("group_date"))
  }

  @Test
  fun `roles and orders fall back to the least`() {
    each(
      SyncEntity.AlbumUserV1, "remote_album_user", "role", "role", data("albumId" to id("a"), "userId" to id("u"), "role" to "x"),
      mapOf("owner" to "owner", "editor" to "editor", "viewer" to "viewer", "curator" to "viewer", MISSING to "viewer"),
    )
    // Kept: SpaceRole.of grants an unknown one nothing.
    each(
      SyncEntity.SharedSpaceMemberV1, "shared_space_member", "role", "role", data("spaceId" to id("s"), "userId" to id("u")),
      mapOf("owner" to "owner", "curator" to "curator", MISSING to "viewer"),
    )
    each(SyncEntity.AlbumV2, "remote_album", "order", "order", data("id" to id("a")), mapOf("asc" to "asc", "desc" to "desc", "random" to "desc", MISSING to "desc"))
    each(SyncEntity.UserV1, "user", "avatar_color", "avatarColor", data("id" to id("u")), mapOf("pink" to "pink", "ultraviolet" to "primary", null to "primary", MISSING to "primary"))
    each(SyncEntity.AuthUserV2, "auth_user", "quota_size_in_bytes", "quotaSizeInBytes", data("id" to id("u")), mapOf(5 to "5", null to "0", MISSING to "0"))
  }

  @Test
  fun `memories of every kind, with or without a year`() {
    val base = data("id" to id("m"), "ownerId" to id("u"), "type" to "x", "data" to data("title" to "Trip"))
    each(
      SyncEntity.MemoryV2, "memory", "type", "type", base,
      mapOf("on_this_day" to "onThisDay", "birthday" to "birthday", "rule" to "rule", "season" to "unknown", MISSING to "unknown"),
    )
    assertEquals(data("title" to "Trip"), stored(SyncEntity.MemoryV2, "memory", base).single()["data"])
    val withoutData: JsonElement? = stored(SyncEntity.MemoryV2, "memory", JsonObject(base - "data")).single()["data"]
    assertEquals(JsonObject(emptyMap()), withoutData)
  }

  @Test
  fun `an edit of an unknown kind is left out and stops nothing`() {
    fun edit(name: String, action: String) = data("id" to id(name), "assetId" to id("a"), "action" to action, "parameters" to data("a" to 1), "sequence" to 1)
    val rows = stored(SyncEntity.AssetEditV1, "asset_edit", edit("1", "crop"), edit("2", "trim"), edit("3", "mirror"), edit("4", "rotate"))
    assertEquals(listOf("crop", "mirror", "rotate"), rows.map { it.value("action") }.sorted())
  }

  @Test
  fun `only this app's metadata of an asset is kept`() {
    fun metadata(key: String) = data("assetId" to id("a"), "key" to key, "value" to data("iCloudId" to "i", "latitude" to "1.5", "createdAt" to NOON))
    assertEquals(emptyList<JsonObject>(), stored(SyncEntity.AssetMetadataV1, "remote_asset_cloud_id", metadata("other-app")))
    val row = stored(SyncEntity.AssetMetadataV1, "remote_asset_cloud_id", metadata("mobile-app")).single()
    assertEquals(listOf("i", "1.5"), listOf(row.value("cloud_id"), row.value("latitude")))
  }

  @Test
  fun `a face of the first version is a visible one`() {
    val row = stored(SyncEntity.AssetFaceV1, "asset_face", data("id" to id("f"), "assetId" to id("a"), "sourceType" to "machine-learning")).single()
    assertEquals(listOf("true", "null"), listOf(row.value("is_visible"), row.value("deleted_at")))
  }

  private companion object {
    const val MISSING = "(missing)"
  }
}
