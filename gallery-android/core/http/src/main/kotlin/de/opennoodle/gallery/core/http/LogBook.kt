package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.AppLog
import de.opennoodle.gallery.core.api.LogLevel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import java.io.OutputStream

/** [dispatcher] is the one [log] writes on, so what was logged before is in what is read. */
class LogBook(
  private val log: FileLog,
  private val settings: NetworkSettings,
  scope: CoroutineScope,
  private val dispatcher: CoroutineDispatcher,
  /** App, device and exit reasons, on top of an export. */
  private val about: () -> List<String> = { emptyList() },
) : AppLog {
  init {
    log.level = settings.state.value.logLevel
  }

  override val level: StateFlow<LogLevel> =
    settings.state.map { it.logLevel }.stateIn(scope, SharingStarted.Eagerly, settings.state.value.logLevel)

  override suspend fun setLevel(level: LogLevel) {
    log.level = level
    settings.update { it.copy(logLevel = level) }
  }

  override suspend fun read(limit: Int): List<String> = withContext(dispatcher) { log.tail(limit) }

  override suspend fun export(to: OutputStream) = withContext(dispatcher) { log.export(to, about()) }

  override suspend fun clear() = withContext(dispatcher) { log.clear() }
}
