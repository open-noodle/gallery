package de.opennoodle.gallery.core.backup

/** Told of every write to the journal, before and after it, and of every phase of a request. A test ends the process there. */
fun interface Steps {
  suspend fun at(step: String)
}
