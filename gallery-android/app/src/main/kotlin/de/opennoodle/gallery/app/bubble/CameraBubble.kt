package de.opennoodle.gallery.app.bubble

import android.app.ActivityManager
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
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
  /** Right from the start: nobody signed in would end what is chosen. */
  private val account: StateFlow<AccountKey?> =
    sessions.map { it.account }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, sessions.value.account)

  /** A choice made as the bubble is turned off must not begin after everything chosen has ended. */
  private val turn = Mutex()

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
    val at = System.currentTimeMillis()
    scope.launch {
      noting("choose") { wantedFor()?.let { journal.aimCamera(it, targets, at) } }
    }
  }

  private suspend fun noting(what: String, block: suspend () -> Unit) = try {
    turn.withLock { block() }
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    log(what, e)
  }

  /** What is chosen ends with it, see [follow]. */
  fun turnOff() = settings.change { it.copy(cameraBubble = false) }

  /** Whether the overlay may run: the setting, the permission to draw over other apps, and somebody signed in. */
  val wanted: Boolean get() = wantedFor() != null

  private fun wantedFor(): AccountKey? = account.value?.takeIf { settings.state.value.cameraBubble && mayDrawOverApps(app) }

  /**
   * Runs the overlay while it is [wanted], and ends what is chosen when it is not: photos never go on into an album or a space with
   * nothing on the screen to say so. Turned on again it begins with nothing chosen. [looks]: the app is back in front, when a
   * service that could not start before can.
   */
  fun follow(looks: Flow<Unit>) {
    scope.launch {
      var runs = false
      // What ended the bubble while no process of the app ran, nobody saw: it ended with the last one, at the latest.
      var unseenSince: Long? = lastEnd()
      combine(settings.state.map { it.cameraBubble }.distinctUntilChanged(), account, merge(looks, permissionChanges()).onStart { emit(Unit) }) { _, _, _ -> }
        .collect {
          val at = unseenSince ?: System.currentTimeMillis()
          unseenSince = null
          if (!wanted) {
            app.stopService(Intent(app, CameraBubbleService::class.java))
            runs = false
          } else if (!runs) {
            runs = start(app)
          }
          noting("end") { journal.endCamera(keep = wantedFor(), at) }
        }
    }
  }

  /** The permission to draw over other apps may be another one, also while the app is not in front. */
  private fun permissionChanges(): Flow<Unit> = callbackFlow {
    val ops = app.getSystemService(AppOpsManager::class.java)
    val listener = AppOpsManager.OnOpChangedListener { _, _ -> trySend(Unit) }
    ops.startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, app.packageName, listener)
    awaitClose { ops.stopWatchingMode(listener) }
  }.conflate()

  /** When the process before this one ended. 0 where Android does not know: rather a photo too few in a shared space. */
  private fun lastEnd(): Long = app.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(app.packageName, 0, 0)
    .firstOrNull { it.processName == app.packageName }?.timestamp ?: 0

  private fun start(context: Context): Boolean = try {
    ContextCompat.startForegroundService(context, Intent(context, CameraBubbleService::class.java))
    true
  } catch (e: IllegalStateException) {
    // Not allowed from the background just now (ForegroundServiceStartNotAllowedException): the next look starts it.
    log("start", e)
    false
  }

  private val SessionState.account: AccountKey? get() = (this as? SessionState.Active)?.session?.account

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
