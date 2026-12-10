package de.opennoodle.gallery.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.EmptyState
import de.opennoodle.gallery.ui.design.components.GroupHeading
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.LoadingSpinner
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.largePageBottom
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One entry of the app's log. [level] and [at] are null for what a file that was cut begins with. */
data class LogEntry(val at: Instant?, val level: LogLevel?, val tag: String, val message: String, val details: String) {
  /** The same of the same entry, also when others have been written since. */
  val key: String get() = "$at $tag ${message.hashCode()} ${details.hashCode()}"
  val text: String get() = if (details.isEmpty()) message else "$message\n$details"

  companion object {
    private val start = Regex("""^(\d{4}-\d\d-\d\dT[\d:.]+Z) ([DIWE]) ([^:]*): (.*)$""")

    /** The lines the log has, newest last, as entries, newest first. */
    fun parse(lines: List<String>): List<LogEntry> {
      val entries = mutableListOf<LogEntry>()
      val more = mutableListOf<String>()
      var head: MatchResult? = null
      fun end() {
        val match = head
        if (match == null) {
          if (more.isNotEmpty()) entries += LogEntry(null, null, "", more.first(), more.drop(1).joinToString("\n"))
        } else {
          val (at, level, tag, message) = match.destructured
          entries += LogEntry(Instant.parse(at), LogLevel.entries.first { it.name.startsWith(level) }, tag, message, more.joinToString("\n"))
        }
        more.clear()
      }
      for (line in lines) {
        val match = start.find(line)
        if (match == null) {
          more += line
        } else {
          end()
          head = match
        }
      }
      end()
      return entries.asReversed()
    }
  }
}

/** The app's own log, newest first, with no token or address in it. Null [lines] while it is read. */
@Composable
fun LogsScreen(
  lines: List<String>?, onShare: () -> Unit, onClear: () -> Unit, onCopy: (String) -> Unit, onBack: (() -> Unit)?, modifier: Modifier = Modifier, zone: ZoneId = ZoneId.systemDefault(),
) {
  var least by rememberSaveable { mutableStateOf(LogLevel.Debug) }
  var opened by rememberSaveable { mutableStateOf<String?>(null) }
  var confirming by rememberSaveable { mutableStateOf(false) }
  val entries = remember(lines) { lines?.let(LogEntry::parse) }
  val shown = remember(entries, least) { entries?.filter { (it.level ?: LogLevel.Error) >= least } }
  val detail = entries?.firstOrNull { it.key == opened }
  OnBack(BackLayer.Details, detail != null) { opened = null }
  if (detail != null) Detail(detail, zone, onCopy, modifier) { opened = null }
  else LargePage(
    tr(S.logs), onBack, modifier,
    actions = {
      RoundButton(SettingsIcons.Delete, tr(S.clear), "clear-logs", tint = MaterialTheme.colorScheme.error, enabled = !lines.isNullOrEmpty()) { confirming = true }
      RoundButton(SettingsIcons.Share, tr(S.share_logs), "share-logs", onClick = onShare)
    },
  ) {
    Column(Modifier.padding(top = largePageTop()).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))) {
      Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup().padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
        for (level in LogLevel.entries) FilterChip(
          level == least, { least = level }, { Text(level.name) }, Modifier.heightIn(min = 48.dp).testTag("level:$level").semantics { role = Role.RadioButton },
        )
      }
      val list = rememberLazyListState()
      LaunchedEffect(least) { list.scrollToItem(0) }
      when {
        shown == null -> LoadingSpinner()
        shown.isEmpty() -> EmptyState(Icons.Logs, tr(if (entries.isNullOrEmpty()) S.settings_logs_empty else S.settings_logs_none), null)
        else -> LazyColumn(Modifier.fillMaxSize().testTag("log"), list) {
          items(shown) { entry ->
            Entry(entry, zone) { opened = entry.key }
            HorizontalDivider()
          }
        }
      }
    }
  }
  if (confirming) {
    Confirm(
      tr(S.settings_logs_clear_title), tr(S.settings_logs_clear_confirmation), tr(S.clear),
      onConfirm = {
        confirming = false
        onClear()
      },
      onDismiss = { confirming = false },
      danger = true,
    )
  }
}

private val LogLevel?.color: Color
  @Composable get() = when (this) {
    LogLevel.Error -> MaterialTheme.colorScheme.error
    LogLevel.Warning -> MaterialTheme.colorScheme.tertiary
    LogLevel.Info -> MaterialTheme.colorScheme.primary
    LogLevel.Debug, null -> MaterialTheme.colorScheme.outline
  }

private val CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", java.util.Locale.ROOT)
private val DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.ROOT)

@Composable
private fun Entry(entry: LogEntry, zone: ZoneId, onOpen: () -> Unit) {
  Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onOpen).testTag("log-entry").padding(horizontal = 16.dp, vertical = 8.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
  ) {
    Box(Modifier.size(10.dp).background(entry.level.color, CircleShape))
    Column(Modifier.weight(1f)) {
      Text(
        entry.text, maxLines = 4, overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr),
      )
      Text(
        listOfNotNull(entry.level?.name, entry.at?.let { CLOCK.format(it.atZone(zone)) }, entry.tag.ifEmpty { null }).joinToString(" · "),
        style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr), color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    Icon(Icons.Forward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

@Composable
private fun Detail(entry: LogEntry, zone: ZoneId, onCopy: (String) -> Unit, modifier: Modifier, onBack: () -> Unit) {
  LargePage(tr(S.log_detail_page_title), onBack, modifier) {
    LazyColumn(
      Modifier.fillMaxSize().testTag("log-detail"),
      contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = largePageTop(), bottom = largePageBottom()),
    ) {
      item {
        Text(
          listOfNotNull(entry.level?.name, entry.at?.let { DAY.format(it.atZone(zone)) }, entry.tag.ifEmpty { null }).joinToString(" · "),
          style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr), color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      item { Part(null, entry.message, "copy-message", onCopy) }
      if (entry.details.isNotEmpty()) item { Part(tr(S.details), entry.details, "copy-details", onCopy) }
    }
  }
}

@Composable
private fun Part(title: String?, text: String, tag: String, onCopy: (String) -> Unit) {
  Column(Modifier.padding(vertical = 8.dp)) {
    Row(verticalAlignment = Alignment.Bottom) {
      Box(Modifier.weight(1f)) { if (title != null) GroupHeading(title) }
      QuietButton(tr(S.copy_to_clipboard), tag) { onCopy(text) }
    }
    Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.medium, MaterialTheme.colorScheme.surfaceContainerHigh) {
      SelectionContainer {
        Text(text, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
      }
    }
  }
}
