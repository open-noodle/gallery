package de.opennoodle.gallery.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import de.opennoodle.gallery.core.db.FlutterDatabase
import de.opennoodle.gallery.core.db.compare
import de.opennoodle.gallery.core.db.takeChoices
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Compares this phone's checksums and album choices with those of the Flutter app, from its exported database in
 * `files/flutter.sqlite`, into `files/comparison.txt`. With `--ez choices true` it takes over the choices first.
 */
class CompareReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val graph = (context.applicationContext as GalleryApp).graph
    val pending = goAsync()
    graph.scope.launch {
      val result = try {
        val core = graph.core.await()
        val account = (core.sessions.state.value as? SessionState.Active)?.session?.account
        val database = checkNotNull(core.database.await()) { "no database" }
        FlutterDatabase.open(BundledSQLiteDriver(), context.filesDir.resolve("flutter.sqlite").path).use {
          if (intent.getBooleanExtra("choices", false)) database.takeChoices(it, checkNotNull(account) { "sign in first" })
          "${database.compare(it, account)}hashing: ${core.device.await()?.hashing?.first()?.phase}\n"
        }
      } catch (e: Exception) {
        "FAILED $e\n"
      }
      context.filesDir.resolve("comparison.tmp").run {
        writeText(result)
        renameTo(context.filesDir.resolve("comparison.txt"))
      }
      pending.finish()
    }
  }
}
