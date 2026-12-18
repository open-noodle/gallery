package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.bench.pure.PureBenchmark
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.nio.file.Files

/**
 * The index of a tenth of the benchmarks' library of 200,000: what is ten times what a laptop needs. The numbers of a phone are BenchmarkTest's
 * and core:db-bench's.
 */
class IndexBenchmark {
  @Test
  fun `build and patch`() {
    val dir = Files.createTempDirectory("index").toFile()
    try {
      val seed = Seed(assets = 20_000, device = 5_000, albums = 200, spaces = 10)
      val db = runBlocking { openDatabase("$dir/core.sqlite").also { seed.fill(it) } }
      val query = MainTimeline(seed.account)
      val snapshot = runBlocking { db.read { query.snapshot(this, 1) } }
      PureBenchmark().assertWithin("build of ${snapshot.size}", 150.0) { runBlocking { db.read { query.snapshot(this, 1) } } }
      val rows = List(100) { snapshot.keyLow(it * (snapshot.size / 100)) }.toSet()
      PureBenchmark().assertWithin("patch of 100", 20.0) { runBlocking { db.read { query.retiled(this, snapshot, rows, 2) } } }
      val keys = List(500) { snapshot.key(it * (snapshot.size / 500)) }
      PureBenchmark().assertWithin("details of 500", 60.0) { runBlocking { db.read { assetDetails(keys, seed.account) } } }
      val some = runBlocking { db.read { query("SELECT id FROM remote_asset WHERE visibility = 'timeline' AND deleted_at IS NULL LIMIT 500") { it.id(0) } } }
      var archive = false
      PureBenchmark().assertWithin("500 archived, and back", 250.0) {
        archive = !archive
        runBlocking { db.write(urgent = true) { patchVisibility(some, if (archive) "archive" else "timeline", 1) } }
      }
      runBlocking { db.close() }
    } finally {
      dir.deleteRecursively()
    }
  }
}
