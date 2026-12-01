package de.opennoodle.gallery.app.platform

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import de.opennoodle.gallery.app.BuildConfig
import de.opennoodle.gallery.core.api.AppLog
import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.core.http.FileLog
import de.opennoodle.gallery.core.http.NetworkSettings
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import java.io.OutputStream
import java.time.Instant

class DeviceLog(
  private val context: Context,
  private val log: FileLog,
  private val settings: NetworkSettings,
  scope: CoroutineScope,
  private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AppLog {
  override val level: StateFlow<LogLevel> =
    settings.state.map { it.logLevel }.stateIn(scope, SharingStarted.Eagerly, settings.state.value.logLevel)

  override suspend fun setLevel(level: LogLevel) {
    settings.update { it.copy(logLevel = level) }
    log.level = level
  }

  override suspend fun read(limit: Int): List<String> = withContext(dispatcher) { log.tail(limit) }

  override suspend fun export(to: OutputStream) = withContext(dispatcher) { log.export(to, about()) }

  override suspend fun clear() = withContext(dispatcher) { log.clear() }

  private fun about(): List<String> = listOf(
    "app ${BuildConfig.APPLICATION_ID} ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
    "device ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
  ) + context.getSystemService(ActivityManager::class.java)
    .getHistoricalProcessExitReasons(context.packageName, 0, EXITS)
    .map { "exit ${Instant.ofEpochMilli(it.timestamp)} reason ${it.reason} status ${it.status} importance ${it.importance} ${it.description.orEmpty()}" }

  private companion object {
    const val EXITS = 10
  }
}
