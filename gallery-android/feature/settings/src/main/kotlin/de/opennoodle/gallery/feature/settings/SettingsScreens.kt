package de.opennoodle.gallery.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.ui.design.components.FormPage
import de.opennoodle.gallery.ui.design.components.PageBar
import de.opennoodle.gallery.ui.design.strings.AppLocale
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr

/** Reachable before sign-in. Each slice adds its own page. */
@Composable
fun SettingsScreen(onBack: () -> Unit, onOpen: (Route) -> Unit, modifier: Modifier = Modifier) {
  FormPage(modifier, tr(S.settings), onBack) {
    Column {
      Entry(tr(S.language), "language") { onOpen(Route.LanguageSettings) }
      Entry(tr(S.advanced), "advanced") { onOpen(Route.AdvancedSettings) }
      Entry(tr(S.on_this_device), "device-index") { onOpen(Route.DeviceIndex) }
      Entry(tr(S.logs), "logs") { onOpen(Route.Logs) }
    }
  }
}

@Composable
internal fun Entry(title: String, tag: String, subtitle: String? = null, onClick: () -> Unit) {
  Column(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick).testTag(tag).padding(vertical = 12.dp),
    Arrangement.Center,
  ) {
    Text(title, style = MaterialTheme.typography.bodyLarge)
    subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
  }
}

@Composable
internal fun Choice(title: String, selected: Boolean, tag: String, onClick: () -> Unit) {
  Row(
    Modifier.fillMaxWidth().heightIn(min = 52.dp).selectable(selected, role = Role.RadioButton, onClick = onClick).testTag(tag),
    Arrangement.spacedBy(16.dp),
    Alignment.CenterVertically,
  ) {
    RadioButton(selected, null, Modifier.clearAndSetSemantics { })
    Text(title, style = MaterialTheme.typography.bodyLarge)
  }
}

/** [current] is null while the device's language is followed. */
@Composable
fun LanguageScreen(shipped: List<AppLocale>, current: AppLocale?, onChoose: (AppLocale?) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier) {
  var query by rememberSaveable { mutableStateOf("") }
  val languages = remember(shipped) { shipped.map { it to nameOf(it) }.sortedBy { (_, name) -> name.lowercase() } }
  val found = remember(languages, query) { search(languages, query) }
  val list = rememberLazyListState()
  // The list would otherwise stay at the language it showed first.
  LaunchedEffect(query) { list.scrollToItem(0) }
  Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
    Column(Modifier.safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
      PageBar(tr(S.language), onBack)
      OutlinedTextField(
        query, { query = it },
        Modifier.widthIn(max = 528.dp).fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp).testTag("language-search"),
        placeholder = { Text(tr(S.language_search_hint)) },
        singleLine = true,
      )
      LazyColumn(Modifier.widthIn(max = 528.dp).fillMaxWidth().selectableGroup().padding(horizontal = 24.dp), list) {
        if (query.isBlank()) item { Choice(tr(S.settings_device_language), current == null, "language:device") { onChoose(null) } }
        items(found, key = { it.first.tag }) { (locale, name) ->
          Choice(name, locale == current, "language:${locale.tag}") { onChoose(locale) }
        }
        if (found.isEmpty()) item { Text(tr(S.language_no_results_title), Modifier.padding(vertical = 24.dp)) }
      }
    }
  }
}

/** Each language by its own name. */
internal fun nameOf(locale: AppLocale): String = locale.locale.let { it.getDisplayName(it) }.replaceFirstChar(Char::uppercase)

/** By its own name, its English one, or its tag. */
internal fun search(languages: List<Pair<AppLocale, String>>, query: String): List<Pair<AppLocale, String>> {
  val wanted = query.trim()
  if (wanted.isEmpty()) return languages
  return languages.filter { (locale, name) ->
    name.contains(wanted, ignoreCase = true) ||
      locale.locale.getDisplayName(java.util.Locale.ENGLISH).contains(wanted, ignoreCase = true) ||
      locale.tag.startsWith(wanted, ignoreCase = true)
  }
}
