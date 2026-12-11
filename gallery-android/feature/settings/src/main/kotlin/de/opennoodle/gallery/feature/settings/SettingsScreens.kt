package de.opennoodle.gallery.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.ui.design.components.FormPage
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.ActionRow
import de.opennoodle.gallery.ui.design.components.EmptyState
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.components.StatusIcons
import de.opennoodle.gallery.ui.design.strings.AppLocale
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics

/** A part of the settings. Each slice adds its own page, with what it needs. */
private enum class Section(val route: Route, val title: StringKey, val subtitle: StringKey?, val tag: String, val icon: ImageVector) {
  Preferences(Route.PreferenceSettings, S.preferences_settings_title, S.preferences_settings_subtitle, "preferences", Icons.Palette),
  PhotoGrid(Route.PhotoGridSettings, S.photo_grid, null, "photo-grid", Icons.Photos),
  Viewer(Route.ViewerSettings, S.asset_viewer_settings_title, S.asset_viewer_settings_subtitle, "viewer", Icons.Show),
  Backup(Route.BackupOptions, S.backup, S.backup_settings_subtitle, "backup", StatusIcons.CloudUpload),
  Notifications(Route.NotificationSettings, S.notifications, null, "notifications", StatusIcons.Notifications),
  Language(Route.LanguageSettings, S.language, S.setting_languages_subtitle, "language", Icons.Language),
  Networking(Route.NetworkingSettings, S.networking_settings, S.networking_subtitle, "networking", SettingsIcons.Wifi),
  Advanced(Route.AdvancedSettings, S.advanced, S.advanced_settings_tile_subtitle, "advanced", Icons.Wrench),
  Sync(Route.SyncStatus, S.sync_status, S.sync_status_subtitle, "sync-status", SettingsIcons.Sync),
  Device(Route.DeviceIndex, S.on_this_device, null, "device-index", Icons.Camera),
  Logs(Route.Logs, S.logs, null, "logs", Icons.Logs),
  WhatsNew(Route.WhatsNew, S.whats_new, S.whats_new_settings_subtitle, "whats-new", SettingsIcons.News),
}

/**
 * Reachable before sign-in. [beside]: the window is wide enough for [section], or else the first one, next to the list.
 * [detail] draws a section without a way back, which the list has.
 */
@Composable
fun SettingsScreen(
  onBack: () -> Unit,
  onOpen: (Route) -> Unit,
  modifier: Modifier = Modifier,
  beside: Boolean = false,
  section: Route? = null,
  signedIn: Boolean = true,
  detail: @Composable (Route) -> Unit = { },
) {
  // Whose backup there would be is not known before, nor is there a server whose addresses these would be.
  val sections = Section.entries.filter { signedIn || (it != Section.Backup && it != Section.Networking) }
  if (!beside) {
    FormPage(modifier, tr(S.settings), onBack) {
      Group { for (one in sections) Entry(one, null) { onOpen(one.route) } }
    }
    return
  }
  val shown = section ?: sections.first().route
  Row(modifier.fillMaxSize()) {
    Box(Modifier.width(LIST_WIDTH).consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.End))) {
      FormPage(Modifier, tr(S.settings), onBack) {
        Group(Modifier.selectableGroup()) { for (one in sections) Entry(one, one.route == shown) { onOpen(one.route) } }
      }
    }
    VerticalDivider()
    Box(Modifier.weight(1f).consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Start)).testTag("detail")) { key(shown) { detail(shown) } }
  }
}

/** [selected] null: it opens a page. */
@Composable
private fun Entry(section: Section, selected: Boolean?, onClick: () -> Unit) =
  ActionRow(section.icon, tr(section.title), section.tag, sub = section.subtitle?.let { tr(it) }, selected = selected, onClick = onClick)

private val LIST_WIDTH = 320.dp

@Composable
internal fun Choice(title: String, selected: Boolean, tag: String, onClick: () -> Unit) {
  Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).selectable(selected, role = Role.RadioButton, onClick = onClick).testTag(tag).padding(horizontal = 14.dp),
    Arrangement.spacedBy(12.dp),
    Alignment.CenterVertically,
  ) {
    RadioButton(selected, null, Modifier.clearAndSetSemantics { })
    Text(title, style = MaterialTheme.typography.bodyLarge)
  }
}

/** [current] is null while the device's language is followed. */
@Composable
fun LanguageScreen(shipped: List<AppLocale>, current: AppLocale?, onChoose: (AppLocale?) -> Unit, onBack: (() -> Unit)?, modifier: Modifier = Modifier) {
  var query by rememberSaveable { mutableStateOf("") }
  val languages = remember(shipped) { shipped.map { it to nameOf(it) }.sortedBy { (_, name) -> name.lowercase() } }
  val found = remember(languages, query) { search(languages, query) }
  val list = rememberLazyListState()
  // The list would otherwise stay at the language it showed first.
  LaunchedEffect(query) { list.scrollToItem(0) }
  LargePage(tr(S.language), onBack, modifier) {
    Column(
      Modifier.fillMaxSize().padding(top = largePageTop()).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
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
        if (found.isEmpty()) item { EmptyState(Icons.Language, tr(S.language_no_results_title), null) }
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
