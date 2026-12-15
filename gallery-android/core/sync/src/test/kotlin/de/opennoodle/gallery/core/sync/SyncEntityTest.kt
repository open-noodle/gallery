package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.id
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneId

/** 4.4, rule 3: every type that can come has a reader, and every reader takes what servers older and newer than it send. */
class SyncEntityTest {
  @get:Rule val folder = TemporaryFolder()

  private val schemas = Json.parseToJsonElement(File(System.getProperty("gallery.openapi")).readText())
    .jsonObject.getValue("components").jsonObject.getValue("schemas").jsonObject

  private fun enum(name: String) = schemas.getValue(name).jsonObject.getValue("enum").jsonArray.map { it.jsonPrimitive.content }.toSet()

  private val control = setOf(SyncEntity.SyncAckV1, SyncEntity.SyncResetV1, SyncEntity.SyncCompleteV1)

  @Test
  fun `every entity type of the server is one of ours`() {
    assertEquals(enum("SyncEntityType"), SyncEntity.entries.map { it.name }.toSet())
  }

  /** Asked of servers before Immich 3 (requestTypes); Immich 4 no longer lists them. */
  private val ofOlderServers = setOf("AssetsV1", "PartnerAssetsV1", "AlbumsV1", "AlbumAssetsV1", "AssetFacesV1")

  @Test
  fun `every request type of the server is one of ours`() {
    assertEquals(enum("SyncRequestType"), SyncRequest.entries.map { it.name }.toSet() - ofOlderServers)
  }

  @Test
  fun `every entity type comes with some request, and every request brings what it is named after`() {
    assertEquals(SyncEntity.entries.toSet() - control, SyncRequest.entries.flatMap { it.brings.toList() }.toSet())
    for (request in SyncRequest.entries) {
      // AssetsV2 brings AssetV2: one letter less, the same version.
      val version = request.name.takeLast(2)
      assertTrue("$request", request.brings.any { it.name.endsWith(version) || it.name.startsWith(request.name.dropLast(2).dropLast(1)) })
    }
  }

  /**
   * Which the Flutter app leaves alone, with their DTOs as the server's `SyncItem` has them (gallery 1379,
   * specs/2026-12-04-space-people-sync-design.md).
   */
  private val nativeOnly = mapOf(
    SyncEntity.SharedSpacePersonV1 to "SyncSharedSpacePersonV1", SyncEntity.SharedSpacePersonBackfillV1 to "SyncSharedSpacePersonV1",
    SyncEntity.SharedSpacePersonDeleteV1 to "SyncSharedSpacePersonDeleteV1",
    SyncEntity.SharedSpaceAssetFaceCreateV1 to "SyncAssetFaceV3", SyncEntity.SharedSpaceAssetFaceUpdateV1 to "SyncAssetFaceV3",
    SyncEntity.SharedSpaceAssetFaceBackfillV1 to "SyncAssetFaceV3",
    SyncEntity.SharedSpacePersonFaceV1 to "SyncSharedSpacePersonFaceV1", SyncEntity.SharedSpacePersonFaceBackfillV1 to "SyncSharedSpacePersonFaceV1",
    SyncEntity.SharedSpacePersonFaceDeleteV1 to "SyncSharedSpacePersonFaceDeleteV1",
    SyncEntity.SharedSpacePersonAliasV1 to "SyncSharedSpacePersonAliasV1", SyncEntity.SharedSpacePersonAliasDeleteV1 to "SyncSharedSpacePersonAliasDeleteV1",
    SyncEntity.FaceIdentityFavoriteV1 to "SyncFaceIdentityFavoriteV1", SyncEntity.FaceIdentityFavoriteDeleteV1 to "SyncFaceIdentityFavoriteV1",
    SyncEntity.PersonIdentityV1 to "SyncPersonIdentityV1", SyncEntity.PersonIdentityDeleteV1 to "SyncPersonIdentityV1",
  )

  // The DTO of every type, as the Flutter app maps them, and those it leaves alone.
  private val dtos: Map<SyncEntity, String> by lazy {
    val mobile = File(System.getProperty("gallery.mobile"), "lib/infrastructure/repositories")
    val entry = Regex("""SyncEntityType\.(\w+): (Sync\w+)\.fromJson""")
    val found = listOf("sync_api.repository.dart", "gallery_sync_stream.repository.dart")
      .flatMap { entry.findAll(mobile.resolve(it).readText()).map { m -> m.groupValues }.toList() }
      .associate { (_, type, dto) -> SyncEntity.valueOf(type.replaceFirstChar(Char::uppercase)) to dto }
    // Flutter reads these with a later version of the same fields.
    assertEquals(SyncEntity.entries.toSet() - control - nativeOnly.keys, found.keys)
    found + nativeOnly
  }

  private fun properties(dto: String) = schemas.getValue(dto).jsonObject["properties"]?.jsonObject.orEmpty()

  private fun required(dto: String) = schemas.getValue(dto).jsonObject["required"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }.toSet()

  /** OpenAPI 3.0 says `nullable`; 3.1 makes null one of the types, or one of `anyOf`. */
  private fun nullable(dto: String) = properties(dto).filterValues { property ->
    val schema = property.jsonObject
    schema["nullable"]?.jsonPrimitive?.content == "true" || JsonPrimitive("null") in (schema["type"] as? JsonArray).orEmpty() ||
      schema["anyOf"]?.jsonArray.orEmpty().any { it.jsonObject["type"] == JsonPrimitive("null") }
  }.keys

  /** The type that is not null. */
  private fun typeOf(schema: JsonObject): String? = when (val type = schema["type"]) {
    is JsonArray -> type.map { it.jsonPrimitive.content }.singleOrNull { it != "null" }
    else -> type?.jsonPrimitive?.content
  }

  /** Stored by neither app (fixtures/sync/README.md), each with what would miss it. */
  private val dropped = mapOf(
    "SyncAuthUserV1" to setOf("deletedAt", "oauthId", "storageLabel"),
    "SyncAuthUserV2" to setOf("deletedAt", "oauthId", "storageLabel"),
    "SyncUserV1" to setOf("deletedAt"),
    "SyncAssetExifV1" to setOf("modifyDate", "fps", "profileDescription"),
    "SyncSharedSpaceLibraryV1" to setOf("updatedAt"),
    "SyncMemoryV2" to setOf("updatedAt"),
    "SyncAssetOcrDeleteV1" to setOf("id", "deletedAt"),
    // A person's id is theirs alone; the space is said so that a client may find them without it.
    "SyncSharedSpacePersonDeleteV1" to setOf("spaceId"),
  )

  private class Recording(private val data: Map<String, JsonElement>, val asked: MutableSet<String> = mutableSetOf()) : Map<String, JsonElement> by data {
    override fun get(key: String): JsonElement? = data[key].also { asked += key }
  }

  @Test
  fun `every field the server sends is read, or is listed as dropped`() {
    for ((entity, dto) in dtos) {
      val recording = Recording(sample(dto))
      entity.read(Payload(JsonObject(recording)))
      val dropped = dropped[dto].orEmpty()
      assertEquals("$entity leaves out", emptySet<String>(), properties(dto).keys - dropped - recording.asked)
      assertEquals("$entity reads after all", emptySet<String>(), dropped intersect recording.asked)
    }
  }

  /** A pending reset is acknowledged by the type it resets, and only `AssetOcrV1` can be (SyncEngineTest). */
  private fun idsOf(dto: String) = if (dto == "SyncPendingResetV1") ids + "type" else ids

  private val ids = setOf("id", "assetId", "albumId", "userId", "spaceId", "personId", "memoryId", "stackId", "libraryId", "folderId", "editId", "assetFaceId", "ownerId", "sharedById", "sharedWithId", "createdById", "primaryAssetId", "identityId")

  /** A value for every field, valid for its schema. */
  private fun sample(dto: String): Map<String, JsonElement> = properties(dto).mapValues { (name, schema) ->
    if (dto == "SyncPendingResetV1" && name == "type") JsonPrimitive("AssetOcrV1") else sample(name, schema.jsonObject)
  }

  private fun sample(name: String, schema: JsonObject): JsonElement {
    val ref = (schema["\$ref"] ?: schema["allOf"]?.jsonArray?.get(0)?.jsonObject?.get("\$ref") ?: schema["anyOf"]?.jsonArray?.get(0)?.jsonObject?.get("\$ref"))
      ?.jsonPrimitive?.content?.substringAfterLast('/')
    if (ref != null) return schemas.getValue(ref).jsonObject.getValue("enum").jsonArray[0]
    return when (typeOf(schema)) {
      "boolean" -> JsonPrimitive(true)
      "integer", "number" -> JsonPrimitive(7)
      "object" -> JsonObject(mapOf("iCloudId" to JsonPrimitive("x")))
      else -> when {
        schema["format"]?.jsonPrimitive?.content == "date-time" -> JsonPrimitive("2026-01-02T03:04:05.006Z")
        name == "id" || name.endsWith("Id") -> JsonPrimitive(id(name))
        name == "key" -> JsonPrimitive("mobile-app")
        else -> JsonPrimitive("text")
      }
    }
  }

  /** Everything a field may become that is not what this version expects. */
  private val surprises = listOf(
    JsonNull, JsonPrimitive("a value of a later version"), JsonPrimitive(3), JsonPrimitive(1e300), JsonPrimitive(true),
    JsonArray(emptyList()), JsonObject(emptyMap()), JsonPrimitive(""),
  )

  @Test
  fun `a field that is missing or strange stops nothing, unless it is the id`() = runBlocking {
    Rig(folder.root, okhttp3.HttpUrl.Builder().scheme("http").host("localhost").build(), RemoteId.parse(id("viewer"))!!).use { rig ->
      val viewer = Viewer(rig.session.account.userId, 0, ZoneId.of("UTC"))
      var read = 0
      for ((entity, dto) in dtos) {
        val sample = sample(dto)
        for (name in sample.keys) {
          val variants = listOf<JsonElement?>(null) + surprises
          for (value in variants) {
            val data = JsonObject(if (value == null) sample - name else sample + (name to value))
            val change = try {
              entity.read(Payload(data))
            } catch (e: Undecodable) {
              if (name !in idsOf(dto)) fail("$entity without its $name ($value): ${e.message}")
              continue
            }
            read++
            rig.db.write { write(listOf(change), viewer) }
          }
        }
      }
      assertTrue("$read variants", read > 2_000)
    }
  }

  @Test
  fun `a line without its id is unreadable`() {
    for ((entity, dto) in dtos) {
      for (name in required(dto).filter { it in idsOf(dto) - dropped[dto].orEmpty() && it !in nullable(dto) }) {
        // An album whose owner is not named here has one among its users.
        if (entity == SyncEntity.AlbumV1 && name == "ownerId") continue
        assertThrows("$entity without $name", Undecodable::class.java) { entity.read(Payload(JsonObject(sample(dto) - name))) }
      }
    }
  }

  @Test
  fun `a newer server's fields are ignored`() {
    for ((entity, dto) in dtos) assertNotNull(entity.read(Payload(JsonObject(sample(dto) + ("invented" to JsonObject(emptyMap()))))))
  }

  // Times

  @Test
  fun `times in every form servers have sent`() {
    val expected = mapOf(
      "2026-03-14T23:30:15.482Z" to 1_773_531_015_482,
      "1970-01-01T00:00:00.000Z" to 0L,
      "1969-12-31T23:59:59.999Z" to -1L,
      "2024-02-29T12:00:00.000Z" to 1_709_208_000_000,
      "2024-02-30T12:00:00.000Z" to null,
      "2026-03-14T23:30:15Z" to 1_773_531_015_000,
      "2026-03-14T23:30:15.482123Z" to 1_773_531_015_482,
      "2026-03-15T01:30:15.482+02:00" to 1_773_531_015_482,
      "2026-03-14T23:30:15.482" to 1_773_531_015_482,
      "1990-05-06" to 641_952_000_000,
      "-004712-03-04T00:00:00.000Z" to java.time.LocalDate.of(-4712, 3, 4).toEpochDay() * 86_400_000,
      "+012345-01-01T00:00:00.000Z" to java.time.LocalDate.of(12_345, 1, 1).toEpochDay() * 86_400_000,
      "yesterday" to null,
      "" to null,
    )
    for ((text, millis) in expected) assertEquals(text, millis, parseTime(text))
  }

  @Test
  fun `the quick reading of a time agrees with Java's on every day of four centuries`() {
    var day = java.time.LocalDate.of(1850, 1, 1)
    while (day.year < 2250) {
      val text = "${day}T23:59:58.997Z"
      assertEquals(text, java.time.Instant.parse(text).toEpochMilli(), parseTime(text))
      day = day.plusDays(1)
    }
  }

  @Test
  fun `durations of the first asset payload`() {
    val expected = mapOf(
      "0:00:12.345000" to 12_345L, "00:00:00.000" to 0L, "1:02:03" to 3_723_000L, "25:00:00.5" to 90_000_500L, "12" to null, "a:b:c" to null,
      "" to null,
    )
    for ((text, millis) in expected) assertEquals(text, millis, parseDuration(text))
  }
}
