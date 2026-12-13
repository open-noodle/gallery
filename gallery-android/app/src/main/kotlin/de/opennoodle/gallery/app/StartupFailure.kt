package de.opennoodle.gallery.app

import android.app.Activity
import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.http.FileLog
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import java.io.OutputStream

/**
 * One try to come up. What it has opened before it fails is closed, the last first, and what it has started in [scope] has ended
 * before the next one begins: two tries never have the database open at once.
 */
class Attempt(parent: CoroutineScope) {
  val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext.job))
  private val closers = ArrayDeque<suspend () -> Unit>()

  fun ifItFails(close: suspend () -> Unit) {
    closers.addFirst(close)
  }

  internal suspend fun undo(cause: Throwable) = withContext(NonCancellable) {
    scope.coroutineContext.job.cancelAndJoin()
    for (close in closers) {
      try {
        close()
      } catch (e: Exception) {
        cause.addSuppressed(e)
      }
    }
  }
}

/** Comes up in the end: a start that fails waits to be [retry]ed, and what depends on it waits with it. */
class Startup<T>(scope: CoroutineScope, private val start: suspend (Attempt) -> T) {
  private val current = MutableStateFlow<Exception?>(null)
  val failure: StateFlow<Exception?> = current.asStateFlow()
  private var next = CompletableDeferred<Unit>()

  val result: Deferred<T> = scope.async {
    while (true) {
      val attempt = Attempt(scope)
      try {
        return@async start(attempt)
      } catch (e: Exception) {
        attempt.undo(e)
        next = CompletableDeferred()
        current.value = e
        next.await()
        current.value = null
      }
    }
    @Suppress("UNREACHABLE_CODE")
    error("never")
  }

  fun retry() {
    next.complete(Unit)
  }
}

/** The app cannot come up: its database does not open, or is of a later version. */
@Composable
fun StartupFailureScreen(failure: Exception, onRetry: () -> Unit, onCopy: () -> Unit, onShareLogs: () -> Unit, onClear: () -> Unit, modifier: Modifier = Modifier) {
  var confirming by remember { mutableStateOf(false) }
  Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
    Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp)) {
      Problem(tr(S.scaffold_body_error_unrecoverable))
      SelectionContainer(Modifier.padding(vertical = 16.dp)) {
        Text(
          "$failure", Modifier.testTag("startup-failure"),
          style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr),
        )
      }
      MainButton(tr(S.retry), onRetry, Modifier.testTag("retry"))
      TextButton(onCopy, Modifier.heightIn(min = 48.dp).testTag("copy")) { Text(tr(S.copy_to_clipboard)) }
      TextButton(onShareLogs, Modifier.heightIn(min = 48.dp).testTag("share-logs")) { Text(tr(S.share_logs)) }
      TextButton({ confirming = true }, Modifier.heightIn(min = 48.dp).testTag("clear-data")) { Text(tr(S.reset_sqlite_clear_app_data)) }
    }
  }
  if (confirming) {
    Confirm(
      tr(S.reset_sqlite_clear_app_data), tr(S.reset_sqlite_confirmation) + "\n\n" + tr(S.reset_sqlite_confirmation_note), tr(S.confirm),
      onConfirm = onClear, onDismiss = { confirming = false },
    )
  }
}

/** Everything of the app, as after installing it. Ends the process. */
fun clearAppData(activity: Activity) {
  activity.getSystemService(ActivityManager::class.java).clearApplicationUserData()
}

fun copyDetails(activity: Activity, failure: Exception) =
  activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, failure.stackTraceToString()))

/** The log with what stopped the start on top, whichever process wrote the rest. */
fun exportFailure(log: FileLog, failure: Exception, about: List<String>, to: OutputStream) = log.export(to, listOf("start failed: $failure") + about)
