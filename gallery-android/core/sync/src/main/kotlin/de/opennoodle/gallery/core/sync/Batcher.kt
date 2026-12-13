package de.opennoodle.gallery.core.sync

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.TimeSource

/** Collects until nothing has come for [quiet], at most for [longest] and [MOST], and hands over all of it. */
internal class Batcher<T>(private val quiet: Duration, private val longest: Duration, private val handle: suspend (List<T>) -> Unit) {
  private val items = Channel<T>(MOST)

  /** False when it is one too many. */
  fun add(item: T): Boolean = items.trySend(item).isSuccess

  suspend fun run(): Nothing {
    while (true) {
      val batch = mutableListOf(items.receive())
      val since = TimeSource.Monotonic.markNow()
      while (batch.size < MOST) {
        val wait = minOf(quiet, longest - since.elapsedNow())
        if (wait <= Duration.ZERO) break
        batch += withTimeoutOrNull(wait) { items.receive() } ?: break
      }
      handle(batch)
    }
  }

  private companion object {
    const val MOST = 1_024
  }
}
