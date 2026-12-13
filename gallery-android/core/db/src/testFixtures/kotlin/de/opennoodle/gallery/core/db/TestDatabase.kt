package de.opennoodle.gallery.core.db

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlin.coroutines.CoroutineContext

/** The real database, for tests of modules that know nothing of SQLite. */
suspend fun openTestDatabase(path: String, context: CoroutineContext = Dispatchers.IO): CoreDatabase =
  CoreDatabase.open(BundledSQLiteDriver(), path, context = context)
