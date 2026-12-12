package de.opennoodle.gallery.testing

import de.opennoodle.gallery.core.model.timeline.ScrollDrainAction
import de.opennoodle.gallery.core.model.timeline.ScrollResolveOutcome
import de.opennoodle.gallery.core.model.timeline.SegmentKind
import de.opennoodle.gallery.core.model.timeline.StreamState
import de.opennoodle.gallery.core.model.timeline.decideScrollDrain
import de.opennoodle.gallery.core.model.timeline.decideScrollResolve
import de.opennoodle.gallery.core.model.timeline.drainableSegments
import de.opennoodle.gallery.core.model.timeline.findMatchingSegmentIndex
import de.opennoodle.gallery.core.model.timeline.segmentsAreOverview
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.LocalDateTime

/**
 * Replays `fixtures/scroll_drain`. Dates are naive (`yyyy-MM-ddTHH:mm:ss`) and only the calendar day is read. Enum values
 * go over the wire as the Dart names (`switchToDayGrouping`); a name this side does not know throws.
 */
object ScrollDrainRunner : SuiteRunner {
  override val suite = "scroll_drain"
  override val functions = setOf(
    "decideScrollDrain", "findMatchingSegmentIndex", "segmentsAreOverview", "drainableSegments", "decideScrollResolve",
  )

  private fun wire(e: Enum<*>) = e.name.replaceFirstChar(Char::lowercaseChar)

  private fun JsonObject.bool(key: String) = getValue(key).jsonPrimitive.boolean

  private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

  private fun kinds(e: JsonElement?): List<SegmentKind>? = (e as? JsonArray)?.map { k ->
    SegmentKind.entries.singleOrNull { wire(it) == k.jsonPrimitive.content } ?: error("unknown segment kind $k")
  }

  override fun run(fn: String, input: JsonObject): JsonElement = when (fn) {
    "decideScrollDrain" -> buildJsonObject {
      put(
        "action",
        wire(
          decideScrollDrain(
            hasPending = input.bool("hasPending"),
            segmentsLoaded = input.bool("segmentsLoaded"),
            laidOut = input.bool("laidOut"),
            segmentMatched = input.bool("segmentMatched"),
            isOverviewTimeline = input.bool("isOverviewTimeline"),
            attempts = input.getValue("attempts").jsonPrimitive.int,
            maxAttempts = input.getValue("maxAttempts").jsonPrimitive.int,
            pendingSpaceId = input.text("pendingSpaceId"),
            timelineSpaceId = input.text("timelineSpaceId"),
          ),
        ),
      )
    }
    "findMatchingSegmentIndex" -> buildJsonObject {
      val dates = input.getValue("segmentDates").jsonArray.map { d -> d.jsonPrimitive.takeIf { it !is JsonNull }?.let { LocalDateTime.parse(it.content).toLocalDate() } }
      val index = findMatchingSegmentIndex(dates, LocalDateTime.parse(input.getValue("target").jsonPrimitive.content).toLocalDate())
      put("index", index?.let(::JsonPrimitive) ?: JsonNull)
    }
    "segmentsAreOverview" -> buildJsonObject { put("isOverview", segmentsAreOverview(kinds(input["segments"]))) }
    "drainableSegments" -> buildJsonObject {
      val kinds = kinds(input["segments"])
      val state = when (val s = input.getValue("state").jsonPrimitive.content) {
        "data" -> StreamState(kinds, isLoading = false)
        "loading" -> StreamState(null, isLoading = true)
        "loading_with_previous" -> StreamState(kinds, isLoading = true)
        "error" -> StreamState(null, isLoading = false)
        else -> error("unknown stream state $s")
      }
      val out = drainableSegments(state)
      put("segments", out?.let { list -> JsonArray(list.map { JsonPrimitive(wire(it)) }) } ?: JsonNull)
    }
    "decideScrollResolve" -> buildJsonObject {
      put(
        "outcome",
        wire(decideScrollResolve(input.bool("stillMounted"), input.bool("stillHasClients"), input.bool("targetUnchanged"))),
      )
    }
    else -> error("unknown function $fn")
  }
}
