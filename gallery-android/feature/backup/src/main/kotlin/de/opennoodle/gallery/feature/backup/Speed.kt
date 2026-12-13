package de.opennoodle.gallery.feature.backup

import de.opennoodle.gallery.core.backup.Source
import de.opennoodle.gallery.core.backup.UploadingFile

/** Bytes per second over the last few seconds, of all that is on its way together. */
class Speed {
  private class Sample(val at: Long, val bytes: Long)

  private val sent = HashMap<Source, Long>()
  private val samples = ArrayDeque<Sample>()

  /** [at] only moves forward: a clock that counts, not one that tells the time. Null until there is something to tell. */
  fun update(files: List<UploadingFile>, at: Long): Long? {
    var moved = 0L
    for (file in files) {
      val before = sent.put(file.source, file.sent)
      // One that begins anew has sent nothing yet.
      moved += if (before == null || file.sent < before) file.sent else file.sent - before
    }
    sent.keys.retainAll(files.mapTo(HashSet()) { it.source })
    if (files.isEmpty()) {
      samples.clear()
      return null
    }
    samples += Sample(at, moved)
    while (samples.size > 2 && at - samples[1].at >= WINDOW) samples.removeFirst()
    val span = at - samples.first().at
    if (span < SHORTEST) return null
    // What the oldest one has moved was before it.
    return samples.drop(1).sumOf { it.bytes } * 1_000 / span
  }

  private companion object {
    const val WINDOW = 5_000L
    const val SHORTEST = 1_000L
  }
}
