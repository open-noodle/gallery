package de.opennoodle.gallery.core.rest.cleanup

import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** What the user decided for a whole series. Pending until Done → Apply, except [Skip], which marks nothing and is never saved. */
enum class SeriesDecision(val wire: String) {
  /** The primary button or a swipe right: each frame kept or trashed by its mark. */
  AsSet("asSet"),

  /** Bursts, applied while "Stack instead" is on: one stack, the suggested frame on top. */
  Stack("stack"),

  /** Duplicates, applied while "Not duplicates" is on: dismissed, nothing deleted. */
  Dismiss("dismiss"),

  Skip("skip"),
  ;

  val isPending: Boolean get() = this != Skip

  companion object {
    fun of(wire: String?): SeriesDecision? = entries.firstOrNull { it.wire == wire }
  }
}

/** The chips under the filmstrip. Each changes the selection; none applies it. */
enum class SeriesPick { Suggested, All, Instead }

/** What applying a series' selection does, as its button and its swipe stamp say. */
enum class OutcomeKind { KeepTrash, KeepAll, TrashAll, Stack, Dismiss, Refused }

data class SeriesOutcome(val kind: OutcomeKind, val keep: Int, val trash: Int)

/**
 * The marks of a series session (`library_cleanup_series.dart`): each frame's mark where the user changed it (any other frame follows the
 * suggestion), the series whose "instead" chip is on, and the decision on each series, with an undo stack of whole series decisions.
 */
class SeriesBook {
  private val frames = LinkedHashMap<RemoteId, Boolean>()
  private val instead = LinkedHashSet<RemoteId>()
  private val decisions = LinkedHashMap<RemoteId, SeriesDecision>()
  private val history = ArrayList<Step>()

  private class Step(
    val decisions: MutableList<Pair<RemoteId, SeriesDecision?>>,
    val frames: MutableList<Pair<RemoteId, Boolean?>>,
    val instead: MutableList<Pair<RemoteId, Boolean>>,
  )

  val decided: Map<RemoteId, SeriesDecision> get() = LinkedHashMap(decisions)
  val frameMarks: Map<RemoteId, Boolean> get() = LinkedHashMap(frames)
  val insteadOn: Set<RemoteId> get() = LinkedHashSet(instead)
  val isEmpty: Boolean get() = decisions.values.none { it.isPending } && frames.isEmpty() && instead.isEmpty()
  val canUndo: Boolean get() = history.isNotEmpty()

  fun isKept(series: CleanupSeries, frame: RemoteId): Boolean = frames[frame] ?: (frame in series.suggested)

  /** Flips a frame. With the "instead" chip on every frame shows kept: the chip goes off and the frame flips from what was shown. */
  fun flip(series: CleanupSeries, frame: RemoteId) {
    if (instead.remove(series.id)) {
      series.photos.forEach { frames[it.id] = it.id != frame }
      return
    }
    frames[frame] = !isKept(series, frame)
  }

  /** The details sheet's Keep or Trash on one frame, which turns the chip off too. */
  fun setFrame(series: CleanupSeries, frame: RemoteId, keep: Boolean) {
    if (instead.remove(series.id)) series.photos.forEach { frames[it.id] = true }
    frames[frame] = keep
  }

  fun pick(series: CleanupSeries, pick: SeriesPick) {
    when (pick) {
      SeriesPick.Suggested, SeriesPick.All -> {
        instead.remove(series.id)
        series.photos.forEach { frames[it.id] = pick == SeriesPick.All || it.id in series.suggested }
      }
      SeriesPick.Instead -> if (!instead.remove(series.id)) instead += series.id
    }
  }

  /** Without an undo step: a decided series whose selection changed is applied as it now stands. Null takes it back. */
  fun redecide(series: RemoteId, decision: SeriesDecision?) {
    if (decision == null) decisions.remove(series) else decisions[series] = decision
  }

  fun decide(series: RemoteId, decision: SeriesDecision) = decideMany(listOf(series), decision)

  /** A burst swiped up: "Stack instead" on and applied, one step that gives the chip back as it was. */
  fun stack(series: RemoteId) {
    history += Step(mutableListOf(series to decisions[series]), mutableListOf(), mutableListOf(series to (series in instead)))
    instead += series
    decisions[series] = SeriesDecision.Stack
  }

  /** One undo step. [resetFrames]: back to the suggestion with the chip off ("Keep the suggestion for all"). */
  fun decideMany(ids: List<RemoteId>, decision: SeriesDecision, resetFrames: Map<RemoteId, List<RemoteId>> = emptyMap()) {
    if (ids.isEmpty()) return
    history += Step(
      ids.map { it to decisions[it] }.toMutableList(),
      resetFrames.values.flatten().map { it to frames[it] }.toMutableList(),
      resetFrames.keys.map { it to (it in instead) }.toMutableList(),
    )
    for ((id, list) in resetFrames) {
      list.forEach(frames::remove)
      instead.remove(id)
    }
    ids.forEach { decisions[it] = decision }
  }

  /** Steps back one decision; returns the series it took back. */
  fun undo(): List<RemoteId> {
    if (history.isEmpty()) return emptyList()
    val step = history.removeAt(history.lastIndex)
    for ((id, was) in step.decisions) if (was == null) decisions.remove(id) else decisions[id] = was
    for ((id, was) in step.frames) if (was == null) frames.remove(id) else frames[id] = was
    for ((id, was) in step.instead) if (was) instead += id else instead.remove(id)
    return step.decisions.map { it.first }
  }

  fun clear() {
    frames.clear()
    instead.clear()
    decisions.clear()
    history.clear()
  }

  /** Drops what was applied. Undo steps may point at it, so the history goes too. */
  fun settle(applied: Collection<CleanupSeries>) {
    for (series in applied) {
      decisions.remove(series.id)
      instead.remove(series.id)
      series.photos.forEach { frames.remove(it.id) }
    }
    history.clear()
  }

  fun retainWhere(present: (RemoteId) -> Boolean, frame: (RemoteId) -> Boolean) {
    decisions.keys.retainAll(present)
    instead.retainAll(present)
    frames.keys.retainAll(frame)
    for (step in history) {
      step.decisions.retainAll { present(it.first) }
      step.frames.retainAll { frame(it.first) }
      step.instead.retainAll { present(it.first) }
    }
    history.removeAll { it.decisions.isEmpty() }
  }

  /** A skip is not saved: the series comes back next session. A step that only skipped goes with it. */
  fun toJson(): JsonObject = buildJsonObject {
    putJsonObject("frames") { for ((id, kept) in frames) put("$id", kept) }
    putJsonArray("instead") { instead.forEach { add(JsonPrimitive("$it")) } }
    putJsonObject("decisions") { for ((id, d) in decisions) if (d.isPending) put("$id", d.wire) }
    putJsonArray("history") {
      for (step in history) {
        if (step.decisions.none { (id, was) -> decisions[id]?.isPending == true || was?.isPending == true }) continue
        add(
          buildJsonObject {
            putJsonArray("decisions") {
              step.decisions.forEach { (id, was) -> add(pair(id, was?.takeIf { it.isPending }?.wire?.let { JsonPrimitive(it) } ?: JsonNull)) }
            }
            putJsonArray("frames") { step.frames.forEach { (id, was) -> add(pair(id, was?.let { JsonPrimitive(it) } ?: JsonNull)) } }
            putJsonArray("instead") { step.instead.forEach { (id, was) -> add(pair(id, JsonPrimitive(was))) } }
          },
        )
      }
    }
  }

  companion object {
    private fun pair(id: RemoteId, value: kotlinx.serialization.json.JsonElement) = buildJsonArray {
      add(JsonPrimitive("$id"))
      add(value)
    }

    private fun entries(json: Any?): List<Pair<RemoteId, JsonPrimitive?>> = (json as? JsonArray).orEmpty().mapNotNull { e ->
      val pair = e as? JsonArray ?: return@mapNotNull null
      if (pair.size != 2) return@mapNotNull null
      val id = (pair[0] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(RemoteId::parse) ?: return@mapNotNull null
      id to (pair[1] as? JsonPrimitive)?.takeIf { it !is JsonNull }
    }

    fun fromJson(json: Any?): SeriesBook {
      val book = SeriesBook()
      if (json !is JsonObject) return book
      (json["frames"] as? JsonObject)?.forEach { (key, value) ->
        val id = RemoteId.parse(key)
        val kept = (value as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
        if (id != null && kept != null) book.frames[id] = kept
      }
      (json["instead"] as? JsonArray)?.forEach { v -> (v as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(RemoteId::parse)?.let { book.instead += it } }
      (json["decisions"] as? JsonObject)?.forEach { (key, value) ->
        val id = RemoteId.parse(key)
        val d = SeriesDecision.of((value as? JsonPrimitive)?.contentOrNull)
        if (id != null && d != null && d.isPending) book.decisions[id] = d
      }
      (json["history"] as? JsonArray)?.forEach { raw ->
        val o = raw as? JsonObject ?: return@forEach
        val step = Step(
          entries(o["decisions"]).map { (id, v) -> id to SeriesDecision.of(v?.contentOrNull) }.toMutableList(),
          entries(o["frames"]).map { (id, v) -> id to v?.takeIf { !it.isString }?.booleanOrNull }.toMutableList(),
          entries(o["instead"]).mapNotNull { (id, v) -> v?.takeIf { !it.isString }?.booleanOrNull?.let { id to it } }.toMutableList(),
        )
        if (step.decisions.isNotEmpty()) book.history += step
      }
      return book
    }
  }
}

/** What a series session shows of its marks: read by the card, the list and the finish screen alike. */
data class SeriesMarks(
  val isDuplicates: Boolean,
  val decisions: Map<RemoteId, SeriesDecision> = emptyMap(),
  val frames: Map<RemoteId, Boolean> = emptyMap(),
  val instead: Set<RemoteId> = emptySet(),
) {
  fun isKept(series: CleanupSeries, frame: RemoteId): Boolean = frames[frame] ?: (frame in series.suggested)

  fun isInstead(series: CleanupSeries) = series.id in instead

  /** As the card shows it: every frame kept while the chip is on. */
  fun shownKept(series: CleanupSeries, frame: RemoteId) = isInstead(series) || isKept(series, frame)

  /** What a frame will be once applied. */
  fun willKeep(series: CleanupSeries, frame: RemoteId): Boolean = when (decisions[series.id]) {
    SeriesDecision.Stack, SeriesDecision.Dismiss -> true
    else -> isKept(series, frame)
  }

  /** The primary button's words. */
  fun outcome(series: CleanupSeries): SeriesOutcome {
    val count = series.photos.size
    if (isInstead(series)) return SeriesOutcome(if (isDuplicates) OutcomeKind.Dismiss else OutcomeKind.Stack, count, 0)
    val keep = series.photos.count { isKept(series, it.id) }
    val kind = when {
      keep == count -> OutcomeKind.KeepAll
      keep > 0 -> OutcomeKind.KeepTrash
      // Every copy of a duplicate trashed would delete the photo.
      isDuplicates -> OutcomeKind.Refused
      else -> OutcomeKind.TrashAll
    }
    return SeriesOutcome(kind, keep, count - keep)
  }

  fun decisionFor(series: CleanupSeries): SeriesDecision? = when (outcome(series).kind) {
    OutcomeKind.Refused -> null
    OutcomeKind.Stack -> SeriesDecision.Stack
    OutcomeKind.Dismiss -> SeriesDecision.Dismiss
    else -> SeriesDecision.AsSet
  }

  fun isPending(series: CleanupSeries) = decisions[series.id]?.isPending == true
}
