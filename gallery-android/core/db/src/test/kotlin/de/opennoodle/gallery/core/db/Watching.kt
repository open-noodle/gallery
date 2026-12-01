package de.opennoodle.gallery.core.db

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** A screen that collects the main timeline. */
class Watcher(private val world: World, private val emissions: Channel<Unit>) {
  /** The timeline of the next emission. Fails when there is none. */
  suspend fun next(): List<String> {
    withTimeout(5_000) { emissions.receive() }
    return world.timeline()
  }

  suspend fun isQuiet(): Boolean = withTimeoutOrNull(150) { emissions.receive() } == null
}

suspend fun World.watching(block: suspend Watcher.() -> Unit): Unit = coroutineScope {
  val emissions = Channel<Unit>(Channel.UNLIMITED)
  val job = launch(Dispatchers.Default) { collect(emissions) }
  Watcher(this@watching, emissions).block()
  job.cancelAndJoin()
}

private suspend fun World.collect(emissions: Channel<Unit>) =
  db.observe(MainTimeline(session.account).statements) { }.collect { emissions.send(it) }

