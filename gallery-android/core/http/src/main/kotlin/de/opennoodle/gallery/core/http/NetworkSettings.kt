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

/** What is kept across sign-outs (spec 4.4, rule 9): the server's address, headers, certificate, log level. */
@Serializable
data class StoredNetwork(
  val lastServer: String? = null,
  val headers: List<CustomHeader> = emptyList(),
  val certificate: ClientCertificate? = null,
  val logLevel: LogLevel = LogLevel.Info,
) {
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
}
