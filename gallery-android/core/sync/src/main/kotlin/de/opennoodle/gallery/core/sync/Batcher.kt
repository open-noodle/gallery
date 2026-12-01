package de.opennoodle.gallery.core.sync

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.TimeSource

/** Collects until nothing has come for [quiet], at most for [longest], and hands over all of it. */
internal class Batcher<T>(private val quiet: Duration, private val longest: Duration, private val handle: suspend (List<T>) -> Unit) {
  private val items = Channel<T>(Channel.UNLIMITED)

  fun add(item: T) {
    items.trySend(item)
  }

  suspend fun run(): Nothing {
    while (true) {
      val batch = mutableListOf(items.receive())
      val since = TimeSource.Monotonic.markNow()
      while (true) {
        val wait = minOf(quiet, longest - since.elapsedNow())
        if (wait <= Duration.ZERO) break
        batch += withTimeoutOrNull(wait) { items.receive() } ?: break
      }
      handle(batch)
    }
  }
}
