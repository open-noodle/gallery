package de.opennoodle.gallery.core.db

import androidx.sqlite.driver.bundled.BundledSQLiteDriver

/** With the SQLite the app bundles, for tests of modules that must not know which one that is. */
suspend fun openDatabase(path: String): CoreDatabase = CoreDatabase.open(BundledSQLiteDriver(), path)
