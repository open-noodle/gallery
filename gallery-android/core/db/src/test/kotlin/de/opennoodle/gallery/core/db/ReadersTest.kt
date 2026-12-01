package de.opennoodle.gallery.core.db

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Test
import kotlin.random.Random

class ReadersTest {
  @Test
  fun `a read that is cancelled while it waits for a connection takes none with it`() = world {
    coroutineScope {
      val random = Random(1)
      repeat(300) {
        // More than there are connections, cancelled while they are handed from one to the next.
        val reads = List(12) { launch(Dispatchers.Default) { db.read { long("SELECT count(*) FROM device_asset") } } }
        repeat(random.nextInt(200)) { yield() }
        reads.filterIndexed { i, _ -> i % 2 == 0 }.forEach { it.cancelAndJoin() }
        reads.joinAll()
      }
    }
    // All of them at once, one inside the other.
    withTimeout(5_000) { db.read { db.read { db.read { long("SELECT 1") } } } }
  }
}
