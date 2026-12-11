package de.opennoodle.gallery.core.db

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/** A screen that collects the main timeline. */
class Watcher(private val world: World, private val emissions: Channel<Unit>) {
  /** The timeline of the next emission. Fails when there is none. */
  suspend fun next(): List<String> {
    withTimeout(LONG) { emissions.receive() }
    return world.timeline()
  }
}

suspend fun World.watching(block: suspend Watcher.() -> Unit): Unit = coroutineScope {
  val emissions = Channel<Unit>(Channel.UNLIMITED)
  val job = launch(Dispatchers.Default) { collect(emissions) }
  Watcher(this@watching, emissions).block()
  job.cancelAndJoin()
}

private suspend fun World.collect(emissions: Channel<Unit>) =
  db.observe(MainTimeline(session.account).statements) { }.collect { emissions.send(it) }

/** On one thread and a clock of its own: what has not come when nothing is left to do does not come. */
@OptIn(ExperimentalPathApi::class)
fun single(block: suspend TestScope.(World) -> Unit) {
  val dir = Files.createTempDirectory("core-db")
  try {
    runTest {
      val path = dir.resolve("core.sqlite").toString()
      val db = CoreDatabase.open(BundledSQLiteDriver(), path, context = StandardTestDispatcher(testScheduler))
      val world = World(db, path)
      db.write { startSession(world.session) }
      block(world)
      db.close()
    }
  } finally {
    dir.deleteRecursively()
  }
}

/** [watching] like that: `heard` is how often the screen heard of something since it was last asked. */
@OptIn(ExperimentalCoroutinesApi::class)
fun listening(block: suspend World.(heard: () -> Int) -> Unit) = single { world ->
  val emissions = Channel<Unit>(Channel.UNLIMITED)
  val job = launch { world.collect(emissions) }
  world.block {
    advanceUntilIdle()
    generateSequence { emissions.tryReceive().getOrNull() }.count()
  }
  job.cancelAndJoin()
}
