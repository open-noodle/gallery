package de.opennoodle.gallery.app

import android.app.Activity
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.app.background.AndroidHealth
import de.opennoodle.gallery.core.api.AddressCheck
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.feature.settings.CacheState
import de.opennoodle.gallery.feature.settings.LogsScreen
import de.opennoodle.gallery.feature.settings.NetworkingActions
import de.opennoodle.gallery.feature.settings.NetworkingScreen
import de.opennoodle.gallery.feature.settings.NetworkingState
import de.opennoodle.gallery.feature.settings.SyncPageActions
import de.opennoodle.gallery.feature.settings.SyncPageState
import de.opennoodle.gallery.feature.settings.SyncStatusScreen
import de.opennoodle.gallery.feature.settings.TroubleshootScreen
import de.opennoodle.gallery.feature.settings.Troubleshooting
import de.opennoodle.gallery.feature.settings.WhatsNew
import de.opennoodle.gallery.feature.settings.WhatsNewDialog
import de.opennoodle.gallery.feature.settings.WhatsNewScreen
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** The sections of the settings. */
@Composable
internal fun SettingsSection(route: Route, onBack: (() -> Unit)?, graph: AppGraph, core: AppCore, model: MainViewModel, activity: Activity) {
  when (route) {
    Route.NetworkingSettings -> Networking(graph, core, model, activity, onBack)
    Route.SyncStatus -> SyncStatusPage(graph, core, activity, onBack)
    Route.WhatsNew -> WhatsNewScreen(onBack)
    Route.Logs -> Logs(core, activity, onBack)
    else -> Unit
  }
}

@Composable
private fun Networking(graph: AppGraph, core: AppCore, model: MainViewModel, activity: Activity, onBack: (() -> Unit)?) {
  val link by core.connection.link.collectAsStateWithLifecycle()
  val addresses by core.addresses.settings.collectAsStateWithLifecycle()
  val checks by core.addresses.checks.collectAsStateWithLifecycle()
  var access by remember { mutableStateOf(core.wifi.access()) }
  var localNetworkAllowed by remember { mutableStateOf(AndroidHealth.mayReachLocalNetwork(activity)) }
  var nameFailed by rememberSaveable { mutableStateOf(false) }
  LifecycleResumeEffect(core) {
    access = core.wifi.access()
    localNetworkAllowed = AndroidHealth.mayReachLocalNetwork(activity)
    onPauseOrDispose { }
  }
  val actions = remember(core, activity) {
    object : NetworkingActions {
      private fun go(work: suspend () -> Unit) {
        graph.scope.launch { work() }
      }

      override fun setEnabled(on: Boolean) = go { core.addresses.setEnabled(on) }
      override fun disclose() = go { core.addresses.disclose() }
      override fun refreshAccess() {
        access = core.wifi.access()
      }

      override fun openAppSettings() = activity.settings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, own = true)
      override fun openLocationSettings() = activity.settings(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
      override fun setWifi(name: String) {
        nameFailed = false
        go { core.addresses.setWifi(name) }
      }

      override fun isAddress(text: String) = core.addresses.addressOf(text) != null
      override fun savable(text: String) = core.addresses.savable(text)
      override fun setLocal(text: String?) = go {
        // A no from before was not about this address.
        if (text != null) core.health.localNetworkAsked(false)
        core.addresses.setLocal(text)?.let { core.addresses.check(it) }
      }
      override fun addExternal(text: String) = go { core.addresses.addExternal(text)?.let { core.addresses.check(it) } }
      override fun changeExternal(id: Int, text: String) = go { if (core.addresses.changeExternal(id, text)) core.addresses.check(id) }
      override fun removeExternal(id: Int) = go { core.addresses.removeExternal(id) }
      override fun moveExternal(id: Int, to: Int) = go { core.addresses.moveExternal(id, to) }
      override fun check(id: Int, yes: AddressCheck.Question?) = go { core.addresses.check(id, yes) }
      override fun openHeaders(id: Int) {
        core.addresses.originOf(id)?.let { origin -> model.navigate { it.push(Route.HeaderSettings(origin)) } }
      }

      override fun useCurrent() = go { nameFailed = !core.addresses.useCurrent() }
    }
  }
  NetworkingScreen(NetworkingState(link, addresses, checks, access, nameFailed, localNetworkAllowed), actions, onBack)
}

private fun Activity.settings(action: String, own: Boolean = false) = try {
  startActivity(Intent(action).apply { if (own) data = "package:$packageName".toUri() })
} catch (_: ActivityNotFoundException) {
}

@Composable
private fun SyncStatusPage(graph: AppGraph, core: AppCore, activity: Activity, onBack: (() -> Unit)?) {
  var resetting by remember { mutableStateOf(false) }
  var resetFailed by remember { mutableStateOf(false) }
  var cleared by remember { mutableStateOf<Boolean?>(null) }
  val first = remember(core) { SyncPageState(core.session != null, null, null, null, core.device.index.value, null, core.sync.status.value) }
  val state by produceState(first, core) {
    val account = core.session?.account
    var last = value
    combine(core.device.index, core.device.hashing, core.device.albums(account), core.sync.status, core.sync.counts) { index, hashing, albums, sync, counts ->
      SyncPageState(account != null, albums.sumOf { it.count }, albums.count { it.count > 0 }, counts, index, hashing, sync).also { last = it }
    }.catch {
      graph.log.write(LogLevel.Error, "sync status", "cannot be read", it)
      emit(last.copy(failed = true))
    }.collect { value = it }
  }
  val actions = remember(core, activity) {
    object : SyncPageActions {
      override fun syncLocal() {
        graph.scope.launch { core.device.refresh() }
      }

      override fun syncRemote() {
        graph.scope.launch { core.sync.sync() }
      }

      override fun hash() {
        graph.scope.launch { core.device.retryFailed() }
      }

      override fun clearFileCache() {
        graph.scope.launch { cleared = core.clearFileCache() }
      }

      override fun reset() {
        resetting = true
        resetFailed = false
        graph.scope.launch {
          // Told where it can be told; what is here goes whatever comes of it, for a database that no longer works too.
          try {
            core.signIn.signOut()
          } catch (e: Exception) {
            graph.log.write(LogLevel.Warning, "reset", "signing out failed", e)
          }
          val done = withContext(Dispatchers.Main) { activity.getSystemService(ActivityManager::class.java).clearApplicationUserData() }
          resetFailed = !done
          resetting = false
        }
      }
    }
  }
  SyncStatusScreen(state.copy(resetting = resetting, resetFailed = resetFailed, cleared = cleared), actions, onBack)
}

@Composable
private fun Logs(core: AppCore, activity: Activity, onBack: (() -> Unit)?) {
  val scope = rememberCoroutineScope()
  var lines by remember { mutableStateOf<List<String>?>(null) }
  LaunchedEffect(Unit) { lines = core.appLog.read(LOG_LINES) }
  val copied = tr(S.copied_to_clipboard)
  LogsScreen(
    lines,
    onShare = { scope.launch { shareLog(activity) { core.appLog.export(it) } } },
    onClear = {
      scope.launch {
        core.appLog.clear()
        lines = core.appLog.read(LOG_LINES)
      }
    },
    onCopy = { text ->
      activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, text))
      // Later versions say it themselves.
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) Toast.makeText(activity, copied, Toast.LENGTH_SHORT).show()
    },
    onBack = onBack,
  )
}

/** For the viewer's and a selection's Troubleshoot, which [AppSettings.troubleshooting] turns on: `Route.Troubleshoot(ref.row)`. */
@Composable
internal fun Troubleshoot(core: AppCore, row: RowKey, leave: () -> Unit) {
  val state by produceState<Troubleshooting>(Troubleshooting.Loading, core, row) {
    value = core.timelines.inspect(row)?.let { Troubleshooting.Found(it) } ?: Troubleshooting.Gone
  }
  TroubleshootScreen(state, leave)
}

internal enum class NewsStep { Nothing, MarkSeen, Show }

/** What's new, once: not to whoever just signed in, nor over another page, nor to whom the phone was handed. */
internal fun newsStep(session: Session, restored: Session?, navigation: Navigation, settings: AppSettings, server: Capabilities): NewsStep {
  val isFree = navigation.tab == Tab.Photos && navigation.pages.isEmpty() && !navigation.searching && !settings.readOnly
  return when {
    session != restored -> if (WhatsNew.isNewer(WhatsNew.RELEASE, settings.seenRelease)) NewsStep.MarkSeen else NewsStep.Nothing
    isFree && WhatsNew.isDue(settings.seenRelease, server) -> NewsStep.Show
    else -> NewsStep.Nothing
  }
}

@Composable
internal fun News(core: AppCore, session: Session, navigation: Navigation, settings: AppSettings, server: Capabilities) {
  var shown by rememberSaveable { mutableStateOf(false) }
  val step = newsStep(session, core.restored, navigation, settings, server)
  LaunchedEffect(step) {
    if (step == NewsStep.Nothing) return@LaunchedEffect
    // First, so that it comes once whatever becomes of it.
    core.appSettings.change { it.copy(seenRelease = WhatsNew.RELEASE) }
    if (step == NewsStep.Show) shown = true
  }
  if (shown && !settings.readOnly) WhatsNewDialog(WhatsNew.of(server).ifEmpty { WhatsNew.highlights }) { shown = false }
}

/** The disk space of pictures, and emptying it. Outlives the page it was asked on. */
internal class ImageCache(private val scope: CoroutineScope, private val core: AppCore, private val activity: Activity) {
  var state by mutableStateOf(CacheState())
    private set

  fun clear() {
    state = state.copy(clearing = true, cleared = null, failed = false)
    scope.launch {
      state = try {
        val size = withContext(Dispatchers.IO) { core.images.diskBytes() }
        withContext(Dispatchers.Main) {
          core.images.clear()
          core.faces.clear()
        }
        state.copy(clearing = false, cleared = Formatter.formatFileSize(activity, size))
      } catch (e: IOException) {
        state.copy(clearing = false, failed = true)
      }
    }
  }

  companion object {
    fun sizeOf(bytes: Long) = if (bytes >= 1L shl 30) "${bytes shr 30} GB" else "${bytes shr 20} MB"
  }
}

private const val LOG_LINES = 2_000
