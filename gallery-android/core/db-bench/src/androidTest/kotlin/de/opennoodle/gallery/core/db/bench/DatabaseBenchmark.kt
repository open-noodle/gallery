package de.opennoodle.gallery.core.db.bench

import android.util.Log
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.core.db.Benchmark
import kotlinx.coroutines.runBlocking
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
}
