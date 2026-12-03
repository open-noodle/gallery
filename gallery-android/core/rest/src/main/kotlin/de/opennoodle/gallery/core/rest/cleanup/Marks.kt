package de.opennoodle.gallery.core.rest.cleanup

import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** A decision on one photo. Nothing reaches the server until the user applies. */
enum class Mark(val wire: String) {
  Keep("keep"), Favorite("favorite"), Trash("trash");

  companion object {
    fun of(wire: String?): Mark? = entries.firstOrNull { it.wire == wire }
  }
}

/**
 * The marks of one session, with a stack of undo steps (`library_cleanup_marks.dart`). A step is one decision (one photo, or "keep the
 * rest" over many) and records what each id was before, so undoing it puts every one back. Not thread-safe: one session owns it.
 */
class MarkBook {
  private val marks = LinkedHashMap<RemoteId, Mark>()
  private val history = ArrayList<MutableList<Pair<RemoteId, Mark?>>>()

  /** In the order they were first made. */
  val all: Map<RemoteId, Mark> get() = LinkedHashMap(marks)
  val isEmpty: Boolean get() = marks.isEmpty()
  val size: Int get() = marks.size
  val canUndo: Boolean get() = history.isNotEmpty()

  operator fun get(id: RemoteId): Mark? = marks[id]

  fun count(mark: Mark) = marks.values.count { it == mark }

  fun ids(mark: Mark): List<RemoteId> = marks.filterValues { it == mark }.keys.toList()

  private fun set(changes: List<Pair<RemoteId, Mark?>>) {
    if (changes.isEmpty()) return
    history += changes.map { (id, _) -> id to marks[id] }.toMutableList()
    apply(changes)
  }

  private fun apply(changes: List<Pair<RemoteId, Mark?>>) {
    for ((id, mark) in changes) if (mark == null) marks.remove(id) else marks[id] = mark
  }

  fun mark(id: RemoteId, mark: Mark) = set(listOf(id to mark))

  /** One undo step. */
  fun markMany(ids: Collection<RemoteId>, mark: Mark) = set(ids.map { it to mark })

  /** Takes one mark off, as one step: the finish screen's rescue. */
  fun clear(id: RemoteId) {
    if (id in marks) set(listOf(id to null))
  }

  /** The grid's tap: none, keep, favourite, trash, none (the web grid's order). */
  fun cycle(id: RemoteId) {
    val order = listOf(null, Mark.Keep, Mark.Favorite, Mark.Trash)
    set(listOf(id to order[(order.indexOf(marks[id]) + 1) % order.size]))
  }

  fun undo(): Boolean {
    if (history.isEmpty()) return false
    apply(history.removeAt(history.lastIndex))
    return true
  }

  fun clear() {
    marks.clear()
    history.clear()
  }

  /** Drops the marks of [ids] once applied. Undo steps may point at them, so the history goes too. */
  fun settle(ids: Collection<RemoteId>) {
    ids.forEach(marks::remove)
    history.clear()
  }

  /** Keeps only the marks of ids [keep] accepts: those of photos no longer in the day or queue are ignored. */
  fun retainWhere(keep: (RemoteId) -> Boolean) {
    marks.keys.retainAll(keep)
    history.forEach { step -> step.retainAll { keep(it.first) } }
    history.removeAll { it.isEmpty() }
  }

  fun toJson(): JsonObject = buildJsonObject {
    putJsonObject("marks") { for ((id, mark) in marks) put("$id", mark.wire) }
    putJsonArray("history") {
      for (step in history) add(buildJsonArray { for ((id, mark) in step) add(buildJsonArray { add(JsonPrimitive("$id")); add(mark?.wire?.let(::JsonPrimitive) ?: JsonNull) }) })
    }
  }

  companion object {
    /** Reads what [toJson] wrote. A damaged entry is left out rather than failing the whole restore. */
    fun fromJson(json: Any?): MarkBook {
      val book = MarkBook()
      if (json !is JsonObject) return book
      (json["marks"] as? JsonObject)?.forEach { (key, value) ->
        val id = RemoteId.parse(key)
        val mark = Mark.of((value as? JsonPrimitive)?.contentOrNull)
        if (id != null && mark != null) book.marks[id] = mark
      }
      (json["history"] as? JsonArray)?.forEach { raw ->
        val step = (raw as? JsonArray)?.mapNotNull { entry ->
          val pair = entry as? JsonArray ?: return@mapNotNull null
          if (pair.size != 2) return@mapNotNull null
          val id = (pair[0] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(RemoteId::parse) ?: return@mapNotNull null
          id to Mark.of((pair[1] as? JsonPrimitive)?.contentOrNull)
        }?.toMutableList()
        if (!step.isNullOrEmpty()) book.history += step
      }
      return book
    }
  }
}
