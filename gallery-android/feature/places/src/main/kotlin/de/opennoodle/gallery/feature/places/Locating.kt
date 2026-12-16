package de.opennoodle.gallery.feature.places

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Where the phone is, and what it takes to ask. */
@Stable
interface Whereabouts {
  /** Android's own switch, for all apps. */
  val isOn: Boolean

  /** Roughly is enough. */
  val isAllowed: Boolean

  /** Null when it cannot be told within a few seconds. */
  suspend fun now(): GeoPoint?
}

class AndroidWhereabouts(private val context: Context) : Whereabouts {
  private val manager = context.getSystemService(LocationManager::class.java)

  override val isOn: Boolean get() = manager?.isLocationEnabled == true
  override val isAllowed: Boolean get() = PERMISSIONS.any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

  /** The first provider that answers, or else where the phone was a moment ago. */
  // Asked for below, and its version is checked where it is named.
  @SuppressLint("MissingPermission", "InlinedApi")
  override suspend fun now(): GeoPoint? {
    val manager = manager ?: return null
    if (!isAllowed) return null
    val on = manager.getProviders(true)
    val asked = listOfNotNull(
      LocationManager.FUSED_PROVIDER.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.S }, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER,
    ).filter { it in on }
    val found = withTimeoutOrNull(PATIENCE_MS) {
      channelFlow { for (provider in asked) launch { ask(manager, provider)?.let { send(it) } } }.firstOrNull()
    } ?: asked.mapNotNull { provider ->
      try {
        manager.getLastKnownLocation(provider)
      } catch (_: SecurityException) {
        null
      }
    }.filter { SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos < RECENT_NS }.maxByOrNull { it.elapsedRealtimeNanos }
    return found?.let { GeoPoint(it.latitude, it.longitude) }
  }

  @SuppressLint("MissingPermission")
  private suspend fun ask(manager: LocationManager, provider: String): Location? = suspendCancellableCoroutine { waiting ->
    val signal = CancellationSignal()
    waiting.invokeOnCancellation { signal.cancel() }
    try {
      manager.getCurrentLocation(provider, signal, context.mainExecutor) { if (waiting.isActive) waiting.resume(it) }
    } catch (_: SecurityException) {
      // Taken away a moment ago.
      if (waiting.isActive) waiting.resume(null)
    }
  }

  companion object {
    val PERMISSIONS = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    private const val PATIENCE_MS = 5_000L
    private const val RECENT_NS = 120_000_000_000L
  }
}

/** What is asked before the phone says where it is (`map_utils.dart`). */
enum class LocateStep { Nothing, TurnOn, ExplainAndAsk, ExplainAndOpenSettings, Locating }

/**
 * [wasAsked]: at some time, by this app. Android will not ask again then, unless it [explains]: this may also be somebody who closed
 * its question without an answer.
 */
fun locateStep(isOn: Boolean, isAllowed: Boolean, wasAsked: Boolean, explains: Boolean): LocateStep = when {
  !isOn -> LocateStep.TurnOn
  isAllowed -> LocateStep.Locating
  wasAsked && !explains -> LocateStep.ExplainAndOpenSettings
  else -> LocateStep.ExplainAndAsk
}

/** Asks for the location on the user's word, says before why, and never asks by itself. */
@Stable
class Locating(private val whereabouts: Whereabouts, private val wasAsked: () -> Boolean, private val explains: () -> Boolean) {
  var step by mutableStateOf(LocateStep.Nothing)
    internal set
  val isBusy: Boolean get() = step == LocateStep.Locating

  fun begin() {
    if (!isBusy) step = locateStep(whereabouts.isOn, whereabouts.isAllowed, wasAsked(), explains())
  }
}

/** [onAsked] is kept by the app, see [locateStep]. [onFound] with null: it could not be told. */
@Composable
fun rememberLocating(whereabouts: Whereabouts, wasAsked: () -> Boolean, onAsked: () -> Unit, onFound: (GeoPoint?) -> Unit): Locating {
  val context = LocalContext.current
  val asked by rememberUpdatedState(wasAsked)
  val found by rememberUpdatedState(onFound)
  val locating = remember(whereabouts, context) {
    Locating(whereabouts, { asked() }) { context.activity()?.let { activity -> AndroidWhereabouts.PERMISSIONS.any(activity::shouldShowRequestPermissionRationale) } ?: false }
  }
  // A question that was open when the window turned is open again.
  var open by rememberSaveable { mutableStateOf(LocateStep.Nothing) }
  LaunchedEffect(locating) { if (locating.step == LocateStep.Nothing && open != LocateStep.Locating) locating.step = open }
  LaunchedEffect(locating.step) { open = locating.step }
  val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
    locating.step = if (answers.values.any { it }) LocateStep.Locating else LocateStep.Nothing
  }
  LaunchedEffect(locating.step) {
    if (locating.step != LocateStep.Locating) return@LaunchedEffect
    val at = whereabouts.now()
    locating.step = LocateStep.Nothing
    found(at)
  }
  val close = { locating.step = LocateStep.Nothing }
  when (locating.step) {
    LocateStep.TurnOn -> Confirm(
      tr(S.map_location_disclosure_title), "${tr(S.map_location_disclosure_content)}\n\n${tr(S.map_location_disclosure_services_off)}", tr(S.map_location_open_settings),
      onConfirm = {
        close()
        context.open(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
      },
      onDismiss = close,
    )
    LocateStep.ExplainAndAsk, LocateStep.ExplainAndOpenSettings -> Confirm(
      // Google Play's prominent disclosure: what is collected, for which feature, that the map never uses it in the background, what
      // becomes of it, and the app's one background use, before Android asks.
      tr(S.map_location_disclosure_title), "${tr(S.map_location_disclosure_content)}\n\n${tr(S.map_location_disclosure_background)}",
      tr(if (locating.step == LocateStep.ExplainAndAsk) S.map_location_allow else S.map_location_open_settings),
      onConfirm = {
        if (locating.step == LocateStep.ExplainAndAsk) {
          close()
          onAsked()
          launcher.launch(AndroidWhereabouts.PERMISSIONS.toTypedArray())
        } else {
          close()
          context.open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
        }
      },
      onDismiss = close,
    )
    LocateStep.Nothing, LocateStep.Locating -> Unit
  }
  return locating
}

private fun Context.open(intent: Intent) {
  try {
    startActivity(intent)
  } catch (_: ActivityNotFoundException) {
  }
}

private tailrec fun Context.activity(): Activity? = this as? Activity ?: (this as? ContextWrapper)?.baseContext?.activity()
