package de.opennoodle.gallery.core.db

import androidx.sqlite.driver.bundled.BundledSQLiteDriver

/** The real database, for tests of modules that know nothing of SQLite. */
suspend fun openTestDatabase(path: String): CoreDatabase = CoreDatabase.open(BundledSQLiteDriver(), path)
