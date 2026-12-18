package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.data
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.id
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.line
import kotlinx.serialization.json.JsonObject
import java.security.MessageDigest
import java.util.Base64

/** Lines as the server writes them, by short names. */
internal fun asset(name: String, owner: String = "viewer", vararg more: Pair<String, Any?>): JsonObject = JsonObject(
  data(
    "id" to id(name), "checksum" to sha1(name), "originalFileName" to "$name.jpg", "type" to "IMAGE", "visibility" to "timeline",
    "ownerId" to id(owner), "isFavorite" to false, "isEdited" to false, "createdAt" to NOON, "deletedAt" to null, "fileCreatedAt" to NOON,
    "fileModifiedAt" to NOON, "localDateTime" to NOON, "duration" to null, "height" to 3000, "width" to 4000, "libraryId" to null,
    "livePhotoVideoId" to null, "stackId" to null, "thumbhash" to null,
  ) + data(*more),
)

internal fun exif(name: String): JsonObject = data("assetId" to id(name), "city" to "Berlin", "fileSizeInByte" to 12345, "make" to "Canon")

internal fun assetLine(name: String, number: Int, type: String = "AssetV2") = line(type, asset(name), "$type|$number")

internal fun complete(number: Int = 999) = line("SyncCompleteV1", JsonObject(emptyMap()), "SyncCompleteV1|$number")

internal fun sha1(text: String): String = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest(text.toByteArray()))

internal const val NOON = "2024-01-01T12:00:00.000Z"
