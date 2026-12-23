package de.opennoodle.gallery.app.bubble

import android.app.AppOpsManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Process
import android.provider.Settings
import androidx.core.net.toUri
import androidx.core.content.ContextCompat
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.CollectionTarget
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.backup.Journal
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.feature.collections.pick.TargetLabel
import de.opennoodle.gallery.feature.collections.pick.targetLabels
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The camera bubble for the whole process (Flutter's `camera_bubble.service.dart` and its Pigeon bridge, without the bridge): what
 * the signed-in account chose, what the bubble shows of it, and whether the overlay runs. The choice is the backup journal's, so a
 * photo taken while it held goes where it was to go however late it is uploaded, and every account has its own.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CameraBubble(
  private val app: Application,
  private val scope: CoroutineScope,
  sessions: StateFlow<SessionState>,
  private val journal: Journal,
  private val settings: AppSettingsPort,
  val collections: CollectionsPort,
  private val log: (String, Throwable?) -> Unit,
) {
  private val account: StateFlow<AccountKey?> =
    sessions.map { (it as? SessionState.Active)?.session?.account }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, null)

  /** What new photos go into now, besides the backup. */
  val chosen: StateFlow<List<CollectionTarget>> = account.flatMapLatest { account ->
    if (account == null) flowOf(emptyList()) else journal.cameraTargets(account)
  }.stateIn(scope, SharingStarted.Eagerly, emptyList())

  /** Their names and covers, for the bubble. */
  val labels: StateFlow<List<TargetLabel>> = chosen.mapLatest { targets ->
    try {
      targetLabels(targets, collections)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      log("labels", e)
      targets.map { TargetLabel(it, "", null) }
    }
  }.stateIn(scope, SharingStarted.Eagerly, emptyList())

  /** While the picker is open the bubble is not shown: it would sit on top of it. */
  val pickerOpen = MutableStateFlow(false)

  val isSignedIn: Boolean get() = account.value != null

  fun choose(targets: List<CollectionTarget>) {
    val account = account.value ?: return
    scope.launch {
      try {
        journal.aimCamera(account, targets, System.currentTimeMillis())
      } catch (e: Exception) {
        if (e is CancellationException) throw e
        log("choose", e)
      }
    }
  }

  fun turnOff() = settings.change { it.copy(cameraBubble = false) }

  /** Whether the overlay may run: the setting, the permission to draw over other apps, and somebody signed in. */
  val wanted: Boolean get() = settings.state.value.cameraBubble && mayDrawOverApps(app) && isSignedIn

  /**
   * Runs the overlay while it is [wanted]. [looks]: moments the permission may have changed (the app back in front), which
   * Android does not tell.
   */
  fun follow(looks: Flow<Unit>) {
    scope.launch {
      combine(settings.state.map { it.cameraBubble }.distinctUntilChanged(), account, looks.onStart { emit(Unit) }) { _, _, _ -> wanted }
        .distinctUntilChanged().collect { on -> if (on) start(app) else app.stopService(Intent(app, CameraBubbleService::class.java)) }
    }
  }

  private fun start(context: Context) {
    try {
      ContextCompat.startForegroundService(context, Intent(context, CameraBubbleService::class.java))
    } catch (e: IllegalStateException) {
      // Not allowed from the background just now (ForegroundServiceStartNotAllowedException): the next look starts it.
      log("start", e)
    }
  }

  companion object {
    fun mayDrawOverApps(context: Context) = Settings.canDrawOverlays(context)

    fun hasUsageAccess(context: Context): Boolean {
      val ops = context.getSystemService(AppOpsManager::class.java) ?: return false
      // Its replacement is Android 16's; minSdk is 30.
      @Suppress("DEPRECATION")
      return ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED
    }

    fun drawOverAppsPage(context: Context) = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${context.packageName}".toUri())

    /** The list of apps: not every phone has a page for one app's usage access. */
    fun usageAccessPage() = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
  }
}
