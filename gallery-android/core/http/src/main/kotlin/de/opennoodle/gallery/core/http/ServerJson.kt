package de.opennoodle.gallery.core.http

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** JSON that came from outside. */
object ServerJson {
  /** Servers of ours stay far below it. Parsing and printing go down the stack with the depth, and the stack ends. */
  private const val DEEPEST = 64

  fun isTooDeep(text: String): Boolean {
    var depth = 0
    var inText = false
    var i = 0
    while (i < text.length) {
      val c = text[i++]
      when {
        inText -> if (c == '\\') i++ else if (c == '"') inText = false
        c == '"' -> inText = true
        c == '[' || c == '{' -> if (++depth > DEEPEST) return true
        c == ']' || c == '}' -> depth--
      }
    }
    return false
  }

  /** Fails with a [SerializationException] whose text says nothing of [text]. */
  fun parse(text: String): JsonElement {
    if (isTooDeep(text)) throw SerializationException("too deep")
    return try {
      Json.parseToJsonElement(text)
    } catch (e: SerializationException) {
      throw SerializationException("no JSON: ${e.javaClass.simpleName}")
    }
  }

  @Serializable
  private class Typed(val type: String)

  /** What an object says it is, whatever else there is in it. Null for what says nothing. */
  fun typeOf(text: String): String? = try {
    // What it does not know it passes over without going down the stack.
    lenient.decodeFromString(Typed.serializer(), text).type
  } catch (_: SerializationException) {
    null
  }

  private val lenient = Json { ignoreUnknownKeys = true }

  fun parseOrNull(text: String): JsonElement? = try {
    parse(text)
  } catch (_: SerializationException) {
    null
  }
}
