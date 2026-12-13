package de.opennoodle.gallery.app.cast

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import de.opennoodle.gallery.core.api.CastReceiver
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.ServerText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor
import kotlin.coroutines.resume

/**
 * Receivers that announce `_googlecast._tcp` on this network, for [SEARCH_MS] as Flutter waits (`CastDiscoveryService`, 3 s), those
 * whose capabilities include a screen (`ca` bit 1, `gcast.service.dart`, `isDisplay`). Named by `fn`, the name the user gave it.
 */
class CastNsd(context: Context) : CastFinder {
  private val nsd = context.getSystemService(NsdManager::class.java)
  private val main: Executor = context.mainExecutor

  override suspend fun find(): List<FoundReceiver> {
    val manager = nsd ?: throw AppException(AppError.Unsupported)
    val seen = ConcurrentLinkedQueue<NsdServiceInfo>()
    val started = CompletableDeferred<Boolean>()
    val listener = object : NsdManager.DiscoveryListener {
      override fun onDiscoveryStarted(serviceType: String) {
        started.complete(true)
      }

      override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
        started.complete(false)
      }

      override fun onServiceFound(info: NsdServiceInfo) {
        seen += info
      }

      override fun onServiceLost(info: NsdServiceInfo) = Unit
      override fun onDiscoveryStopped(serviceType: String) = Unit
      override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
    }
    manager.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
    try {
      if (withTimeoutOrNull(SEARCH_MS) { started.await() } == false) throw AppException(AppError.Unreachable)
      delay(SEARCH_MS)
    } finally {
      runCatching { manager.stopServiceDiscovery(listener) }
    }
    // One at a time: before Android 14 a second resolve while one runs fails.
    val out = LinkedHashMap<String, FoundReceiver>()
    for (info in seen.distinctBy { it.serviceName }) {
      val resolved = withTimeoutOrNull(RESOLVE_MS) { resolve(manager, info) } ?: continue
      receiverOf(resolved)?.let { out.putIfAbsent(it.receiver.id, it) }
    }
    return out.values.toList()
  }

  private suspend fun resolve(manager: NsdManager, info: NsdServiceInfo): NsdServiceInfo? = suspendCancellableCoroutine { done ->
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      val callback = object : NsdManager.ServiceInfoCallback {
        override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
          if (done.isActive) done.resume(null)
        }

        override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
          if (done.isActive && serviceInfo.hostAddresses.isNotEmpty()) {
            done.resume(serviceInfo)
            runCatching { manager.unregisterServiceInfoCallback(this) }
          }
        }

        override fun onServiceLost() = Unit
        override fun onServiceInfoCallbackUnregistered() = Unit
      }
      manager.registerServiceInfoCallback(info, main, callback)
      done.invokeOnCancellation { runCatching { manager.unregisterServiceInfoCallback(callback) } }
    } else {
      @Suppress("DEPRECATION")
      manager.resolveService(info, object : NsdManager.ResolveListener {
        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
          if (done.isActive) done.resume(null)
        }

        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
          if (done.isActive) done.resume(serviceInfo)
        }
      })
    }
  }

  private fun receiverOf(info: NsdServiceInfo): FoundReceiver? {
    val attributes = info.attributes.mapValues { (_, value) -> value?.decodeToString() }
    val capabilities = attributes["ca"]?.toIntOrNull() ?: 0
    if (!isDisplay(capabilities)) return null
    val host = hostOf(info) ?: return null
    val id = attributes["id"]?.takeIf { it.isNotBlank() } ?: info.serviceName
    val name = ServerText.line(attributes["fn"]?.ifBlank { null } ?: info.serviceName).ifEmpty { "Google Cast" }
    return FoundReceiver(CastReceiver(id, name), host, info.port)
  }

  private fun hostOf(info: NsdServiceInfo): String? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) info.hostAddresses.firstOrNull()?.hostAddress else @Suppress("DEPRECATION") info.host?.hostAddress

  companion object {
    const val TYPE = "_googlecast._tcp"
    const val SEARCH_MS = 3_000L
    private const val RESOLVE_MS = 3_000L

    /** Bit 0 of `ca`: it has a screen; a speaker has not. */
    fun isDisplay(capabilities: Int) = capabilities and 1 != 0
  }
}
