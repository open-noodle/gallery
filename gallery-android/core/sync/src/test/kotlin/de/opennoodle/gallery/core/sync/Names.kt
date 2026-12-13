package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.util.Base64

/** Recorded ids are words; here they are UUIDs. So are some checksums, which become bytes that name them. */
internal class Names {
  private val words = HashMap<RemoteId, String>()

  fun id(word: String): String = SyncServerModel.id(word).also { words[RemoteId.parse(it)!!] = word }

  fun of(id: RemoteId) = words[id] ?: "$id"

  fun bytes(bytes: ByteArray) =
    if (bytes[0] == 0.toByte()) String(bytes, 1, bytes.size - 1) else Base64.getEncoder().encodeToString(bytes)

  fun translate(body: String): String = body.lines().filter { it.isNotEmpty() }.joinToString("") { line ->
    val json = Json.parseToJsonElement(line).jsonObject
    val data = json.getValue("data").jsonObject.mapValues { (name, value) ->
      when {
        value !is JsonPrimitive || value is JsonNull || !value.isString -> value
        name == "id" || (name.endsWith("Id") && name != "oauthId") -> JsonPrimitive(id(value.content))
        name == "checksum" || name == "thumbhash" -> JsonPrimitive(base64(value.content))
        else -> value
      }
    }
    "${JsonObject(json + ("data" to JsonObject(data)))}\n"
  }

  private fun base64(text: String) = try {
    Base64.getDecoder().decode(text)
    text
  } catch (_: IllegalArgumentException) {
    Base64.getEncoder().encodeToString(byteArrayOf(0) + text.toByteArray())
  }
}
