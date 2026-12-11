package de.opennoodle.gallery.bench.probe

import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * JSON lines for `tools/bench.py`, which reads them from the system log, and plain lines for a person. The log may drop
 * lines, so records are numbered and the reader refuses a run with a hole.
 */
class Report(private val run: String, private val line: (String) -> Unit) {
  private var seq = 0

  @Synchronized
  fun record(type: String, body: JsonObjectBuilder.() -> Unit) {
    val record = buildJsonObject {
      put("type", type)
      put("run", run)
      put("seq", seq++)
      body()
    }
    line(PREFIX + record)
  }

  fun say(text: String) = line(text)

  companion object {
    const val PREFIX = "J "
  }
}

/** Three decimals; a value JSON cannot hold is zero. */
fun JsonObjectBuilder.number(key: String, value: Float) {
  put(key, if (value.isFinite()) (value * 1000).toDouble().let { Math.round(it) / 1000.0 } else 0.0)
}
