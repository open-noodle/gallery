package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.ClientCertificate
import de.opennoodle.gallery.core.api.CustomHeader
import de.opennoodle.gallery.core.api.LogLevel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

/** What is kept across sign-outs (spec 4.4, rule 9): the server's address, headers, certificate, log level. */
@Serializable
data class StoredNetwork(
  val lastServer: String? = null,
  /** By origin; see [HttpUrl.origin]. */
  val headersByOrigin: Map<String, List<CustomHeader>> = emptyMap(),
  val certificate: ClientCertificate? = null,
  val logLevel: LogLevel = LogLevel.Info,
  /** Belongs to the session, unlike the rest. */
  val addresses: StoredAddresses = StoredAddresses(),
) {
  /** Only what the user set for this server, or for it before it moved to https. */
  fun headersFor(url: HttpUrl): List<CustomHeader> =
    headersByOrigin[url.origin] ?: headersByOrigin.entries.firstOrNull { it.key.toHttpUrl().isSecuredBy(url) }?.value.orEmpty()

  fun certificateIsFor(host: String, port: Int): Boolean {
    val origin = certificate?.origin?.ifEmpty { null }?.toHttpUrl() ?: return false
    return origin.host == host && (origin.port == port || (!origin.isHttps && origin.port == 80 && port == 443))
  }

  override fun toString() = "StoredNetwork(…)"
}

class NetworkSettings(private val file: SealedFile<StoredNetwork>, private val dispatcher: CoroutineDispatcher = Dispatchers.IO) {
  private val access = Mutex()
  private val current = MutableStateFlow(file.read() ?: StoredNetwork())
  val state: StateFlow<StoredNetwork> = current.asStateFlow()

  suspend fun update(change: (StoredNetwork) -> StoredNetwork) = access.withLock {
    val next = change(current.value)
    withContext(dispatcher) { file.write(next) }
    current.value = next
  }

  /** An empty list removes them. */
  suspend fun setHeaders(origin: String, headers: List<CustomHeader>) = update { stored ->
    val others = stored.headersByOrigin - origin
    val kept = headers.filter { it.canBeSent }
    stored.copy(headersByOrigin = if (kept.isEmpty()) others else others + (origin to kept))
  }
}
