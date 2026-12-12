package de.opennoodle.gallery.testing

import de.opennoodle.gallery.core.model.collections.SortOrder
import de.opennoodle.gallery.core.model.collections.SpaceAlbumItem
import de.opennoodle.gallery.core.model.collections.SpaceAlbumSortMode
import de.opennoodle.gallery.core.model.collections.SpaceItem
import de.opennoodle.gallery.core.model.collections.SpaceSortMode
import de.opennoodle.gallery.core.model.collections.filterAndSortSpaceAlbums
import de.opennoodle.gallery.core.model.collections.filterAndSortSpaces
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.Instant

/**
 * Replays `fixtures/collection_sort`. Wire names are the Dart enum names (`photoCount`) and lower-case orders (`asc`); the
 * Kotlin side uses its own spelling. An unknown name throws rather than falling back, so a new mode fails loudly.
 */
object CollectionSortRunner : SuiteRunner {
  override val suite = "collection_sort"
  override val functions = setOf(
    "filterAndSortSpaceAlbums", "filterAndSortSpaces", "spaceAlbumSortMode", "spaceSortMode", "spaceAlbumSortModes",
  )

  private fun <E : Enum<E>> Array<E>.byWire(name: String): E =
    singleOrNull { it.name.replaceFirstChar(Char::lowercaseChar) == name } ?: error("no mode '$name' in ${first().declaringJavaClass.simpleName}")

  private fun wire(e: Enum<*>) = e.name.replaceFirstChar(Char::lowercaseChar)

  private fun JsonObject.instant(key: String): Instant? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let { Instant.parse(it.content) }

  private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.int

  private fun album(o: JsonObject) = SpaceAlbumItem(
    id = o.getValue("id").jsonPrimitive.content,
    name = o.getValue("name").jsonPrimitive.content,
    description = (o["description"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content,
    assetCount = o.getValue("assetCount").jsonPrimitive.int,
    linkedAt = o.instant("linkedAt")!!,
    updatedAt = o.instant("updatedAt")!!,
    createdAt = o.instant("createdAt")!!,
    startDate = o.instant("startDate"),
    endDate = o.instant("endDate"),
  )

  // An absent key (Optional.absent) and an explicit null (Optional.present(null)) both read as no value: Dart treats them alike.
  private fun space(o: JsonObject) = SpaceItem(
    id = o.getValue("id").jsonPrimitive.content,
    name = o.getValue("name").jsonPrimitive.content,
    createdAt = Instant.parse(o.getValue("createdAt").jsonPrimitive.content),
    updatedAt = (o["updatedAt"] as? JsonPrimitive)?.content?.takeIf { it.isNotEmpty() }?.let(Instant::parse),
    lastActivityAt = o.instant("lastActivityAt"),
    memberCount = o.int("memberCount"),
    assetCount = o.int("assetCount"),
  )

  private fun order(o: SortOrder) = o.name.lowercase()

  private fun ids(ids: List<String>, names: List<String>) = buildJsonObject {
    put("ids", JsonArray(ids.map(::JsonPrimitive)))
    put("names", JsonArray(names.map(::JsonPrimitive)))
  }

  override fun run(fn: String, input: JsonObject): JsonElement = when (fn) {
    "filterAndSortSpaceAlbums" -> {
      val mode = SpaceAlbumSortMode.entries.toTypedArray().byWire(input.getValue("mode").jsonPrimitive.content)
      val out = filterAndSortSpaceAlbums(
        input.getValue("items").jsonArray.map { album(it.jsonObject) },
        input.getValue("query").jsonPrimitive.content,
        mode,
        input.getValue("reverse").jsonPrimitive.boolean,
      )
      ids(out.map { it.id }, out.map { it.name })
    }
    "filterAndSortSpaces" -> {
      val mode = SpaceSortMode.entries.toTypedArray().byWire(input.getValue("mode").jsonPrimitive.content)
      val out = filterAndSortSpaces(
        input.getValue("items").jsonArray.map { space(it.jsonObject) },
        input.getValue("query").jsonPrimitive.content,
        mode,
        input.getValue("reverse").jsonPrimitive.boolean,
      )
      ids(out.map { it.id }, out.map { it.name })
    }
    "spaceAlbumSortMode" -> {
      val mode = SpaceAlbumSortMode.entries.toTypedArray().byWire(input.getValue("mode").jsonPrimitive.content)
      val reverse = input.getValue("reverse").jsonPrimitive.boolean
      buildJsonObject {
        put("storeIndex", mode.storeIndex)
        put("label", mode.label)
        put("defaultOrder", order(mode.defaultOrder))
        put("effectiveOrder", order(mode.effectiveOrder(reverse)))
      }
    }
    "spaceSortMode" -> {
      val mode = SpaceSortMode.entries.toTypedArray().byWire(input.getValue("mode").jsonPrimitive.content)
      val reverse = input.getValue("reverse").jsonPrimitive.boolean
      buildJsonObject {
        put("storeIndex", mode.storeIndex)
        put("label", mode.label)
        put("defaultOrder", order(mode.defaultOrder))
        put("effectiveOrder", order(mode.effectiveOrder(reverse)))
      }
    }
    "spaceAlbumSortModes" -> buildJsonObject {
      put("order", JsonArray(SpaceAlbumSortMode.entries.map { JsonPrimitive(wire(it)) }))
      put("labels", JsonArray(SpaceAlbumSortMode.entries.map { JsonPrimitive(it.label) }))
    }
    else -> error("unknown function $fn")
  }
}
