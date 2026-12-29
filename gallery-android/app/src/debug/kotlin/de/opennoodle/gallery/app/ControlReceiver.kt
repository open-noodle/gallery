package de.opennoodle.gallery.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.backup.BackupSettings
import de.opennoodle.gallery.core.backup.VerifyOutcome
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.connect.FindResult
import de.opennoodle.gallery.core.rest.connect.SignInResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Background backup by hand, for tools/device-background.py and tools/overnight.sh. Answers with a line of JSON, as the result of
 * the broadcast: `am broadcast -n PACKAGE/de.opennoodle.gallery.app.ControlReceiver --es do report`.
 *
 * `signin` (server, email, password), `folder` (name: that album alone), `set` (on, mobile, charging, delay), `now`, `pause`
 * (seconds), `verify`, `report`. Not in a release; the shell alone may send it.
 */
class ControlReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val graph = (context.applicationContext as GalleryApp).graph
    val pending = goAsync()
    graph.scope.launch {
      val answer = try {
        val core = graph.core.await()
        val extra = buildJsonObject { handle(core, intent) { key, value -> put(key, value) } }
        JsonObject(extra + report(core))
      } catch (e: Exception) {
        Log.e(TAG, "failed", e)
        buildJsonObject { put("failed", "$e") }
      }
      Log.i(TAG, "$answer")
      pending.setResultData("$answer")
      pending.finish()
    }
  }

  private suspend fun handle(core: AppCore, intent: Intent, put: (String, String) -> Unit) {
    fun text(name: String) = checkNotNull(intent.getStringExtra(name)) { "no $name" }
    val account by lazy { checkNotNull((core.sessions.state.value as? SessionState.Active)?.session?.account) { "sign in first" } }
    suspend fun settings(change: (BackupSettings) -> BackupSettings) = core.backup.choose(account, change(core.backup.settings(account).first()))
    when (val what = text("do")) {
      "report" -> Unit
      "signin" -> {
        val found = core.signIn.find(text("server"))
        val server = (found as? FindResult.Found)?.server ?: error("$found")
        put("signin", if (core.signIn.withPassword(server, text("email"), text("password")) == SignInResult.SignedIn) "SignedIn" else "refused")
      }
      "folder" -> {
        core.device.refresh()
        val albums = core.device.albums(account).first()
        val name = text("name")
        check(albums.any { it.name == name }) { "no album $name in ${albums.map { it.name }}" }
        core.device.choose(account, albums.associate { it.id to if (it.name == name) AlbumSelection.Selected else AlbumSelection.None })
      }
      "set" -> settings { old ->
        BackupSettings(
          intent.getBooleanExtra("on", old.enabled),
          old.rules.copy(intent.getBooleanExtra("mobile", old.rules.photosOnMobileData), intent.getBooleanExtra("mobile", old.rules.videosOnMobileData)),
          intent.getBooleanExtra("charging", old.chargingOnly), intent.getIntExtra("delay", old.delaySeconds), old.pausedUntil,
        )
      }
      "now" -> put("begun", "${core.background.backUpNow()}")
      "pause" -> core.background.pause(intent.getIntExtra("seconds", 0).takeIf { it > 0 }?.let { System.currentTimeMillis() + it * 1_000L })
      "seen" -> core.background.interruptionSeen()
      "verify" -> put("verify", (core.backup.verify() as? VerifyOutcome.Checked)?.result?.counts?.toString() ?: "not possible")
      else -> error("unknown: $what")
    }
  }

  private suspend fun report(core: AppCore) = buildJsonObject {
    val status = core.backup.status()
    val report = core.background.report()
    put("at", System.currentTimeMillis())
    put("reason", status.reason?.name)
    put("photos", status.photos?.name)
    put("checked", status.checkedAt)
    put("stopped", core.backup.stopped.value?.toString())
    put("uploading", status.uploading.size)
    status.totals?.let { put("total", it.total); put("backedUp", it.backedUp); put("waiting", it.waiting); put("confirming", it.confirming); put("hashing", it.hashing); put("shared", it.shared); put("failing", "${it.failing}") }
    put("link", core.connection.link.value?.toString())
    put("running", report.running.joinToString())
    putJsonArray("scheduled") { report.scheduled.forEach { add("${it.kind} ${it.terms} ${it.at}") } }
    put("good", report.goodAt)
    put("interruption", report.interruption?.toString())
    put("health", "${core.health.state.value}")
    putJsonArray("runs") {
      report.runs.forEach { run ->
        addJsonObject {
          put("id", run.id); put("kind", run.kind.name); put("began", run.beganAt); put("ended", run.endedAt); put("why", run.end?.why?.name)
          put("detail", run.end?.detail); put("uploaded", run.uploaded); put("failed", run.failed); put("conditions", run.conditions)
        }
      }
    }
  }

  private companion object {
    const val TAG = "GalleryControl"
  }
}
