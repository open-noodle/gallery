package de.opennoodle.gallery.core.db.bench

import android.util.Log
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.core.db.Benchmark
import de.opennoodle.gallery.core.db.CoreDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Prints its numbers under the tag GalleryDb. Leaves nothing behind; the database is made again on every run. */
@RunWith(AndroidJUnit4::class)
class DatabaseBenchmark {
  @Test
  fun run() {
    val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir, "bench")
    dir.deleteRecursively()
    dir.mkdirs()
    try {
      runBlocking { Benchmark(BundledSQLiteDriver(), dir) { Log.i("GalleryDb", it) }.run() }
    } finally {
      dir.deleteRecursively()
    }
  }

  /** SQLite's exception is another class here than where `:core:db` was compiled. */
  @Test
  fun aFailingStatementIsAnOrdinaryException() {
    val file = File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir, "failing.sqlite")
    runBlocking {
      val db = CoreDatabase.open(BundledSQLiteDriver(), file.path)
      val failure = runCatching { db.write { execute("INSERT INTO nowhere VALUES (1)") } }.exceptionOrNull()
      assertEquals("$failure", true, failure!!.message!!.contains("no such table: nowhere"))
      assertEquals("INSERT INTO nowhere VALUES (1)", failure.suppressed.single().message)
      db.write { execute("DELETE FROM sync_ack") }
      db.close()
    }
    file.parentFile!!.listFiles { it -> it.name.startsWith("failing.sqlite") }!!.forEach { it.delete() }
  }
}
