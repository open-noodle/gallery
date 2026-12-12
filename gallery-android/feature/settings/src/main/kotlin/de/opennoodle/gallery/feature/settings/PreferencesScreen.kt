package de.opennoodle.gallery.feature.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.ShareQuality
import de.opennoodle.gallery.core.api.SpacePick
import de.opennoodle.gallery.core.api.ThemeChoice
import de.opennoodle.gallery.ui.design.components.ActionRow
import de.opennoodle.gallery.ui.design.components.FormPage
import de.opennoodle.gallery.ui.design.components.SwitchRow
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.GroupHeading
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.design.theme.ColorPreset
import de.opennoodle.gallery.ui.design.theme.ThemeMode
import de.opennoodle.gallery.ui.design.theme.ThemeSettings
import de.opennoodle.gallery.ui.design.theme.hasDynamicColor
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics

/** The theme the user chose. A color of another version is the first one here. */
val AppSettings.themeSettings: ThemeSettings
  get() = ThemeSettings(
    when (theme) {
      ThemeChoice.System -> ThemeMode.System
      ThemeChoice.Light -> ThemeMode.Light
      ThemeChoice.Dark -> ThemeMode.Dark
    },
    ColorPreset.entries.firstOrNull { it.name == primaryColor } ?: ColorPreset.Indigo, dynamicColor, colorfulInterface,
  )

/** [hasSpaces]: the server is known to have spaces. [onBar]: to the bar's page; null while nobody is signed in. */
@Composable
fun PreferencesScreen(
  settings: AppSettings,
  hasSpaces: Boolean,
  onChange: ((AppSettings) -> AppSettings) -> Unit,
  onBack: (() -> Unit)?,
  modifier: Modifier = Modifier,
  dynamicColors: Boolean = hasDynamicColor,
  onBar: (() -> Unit)? = null,
) {
  FormPage(modifier, tr(S.preferences_settings_title), onBack) {
    Column {
      GroupHeading(tr(S.theme))
      Group {
        val system = isSystemInDarkTheme()
        SwitchRow(null, tr(S.theme_setting_system_theme_switch), null, settings.theme == ThemeChoice.System, "theme-system") { follow ->
          // What is on screen stays until it is changed.
          onChange { it.copy(theme = if (follow) ThemeChoice.System else if (system) ThemeChoice.Dark else ThemeChoice.Light) }
        }
        if (settings.theme != ThemeChoice.System) SwitchRow(null, tr(S.map_settings_dark_mode), null, settings.theme == ThemeChoice.Dark, "theme-dark") { dark ->
          onChange { it.copy(theme = if (dark) ThemeChoice.Dark else ThemeChoice.Light) }
        }
        PrimaryColor(settings, dynamicColors, onChange)
        SwitchRow(null, tr(S.theme_setting_colorful_interface_title), tr(S.theme_setting_colorful_interface_subtitle), settings.colorfulInterface, "colorful") { on ->
          onChange { it.copy(colorfulInterface = on) }
        }
      }
    }
    if (hasSpaces || onBar != null) Column {
      GroupHeading(tr(S.setting_nav_title))
      Group {
        // Only while somebody is signed in: the bar is theirs. It replaces "Show Spaces", which still says how a bar never
        // arranged looks (spec 6).
        if (onBar != null) ActionRow(SettingsIcons.Bar, tr(S.setting_nav_bar), "bar-settings", sub = tr(S.setting_nav_bar_subtitle), onClick = onBar)
        // Off is the Flutter app's way: a selection with others' photos goes into no space.
        if (hasSpaces) SwitchRow(null, tr(S.setting_spaces_own_photos_only), tr(S.setting_spaces_own_photos_only_subtitle), settings.spacePick == SpacePick.OwnOnly, "space-pick") { on ->
          onChange { it.copy(spacePick = if (on) SpacePick.OwnOnly else SpacePick.AllOrNothing) }
        }
      }
    }
    Column {
      GroupHeading(tr(S.haptic_feedback_title))
      Group { SwitchRow(null, tr(S.enabled), null, settings.haptics, "haptics") { on -> onChange { it.copy(haptics = on) } } }
    }
    // A long press on Share asks each time (slice 16).
    Column {
      GroupHeading(tr(S.default_share_quality))
      Group(Modifier.selectableGroup()) {
        for (quality in ShareQuality.entries) {
          Choice(tr(if (quality == ShareQuality.Original) S.share_original else S.share_preview), settings.shareQuality == quality, "share:$quality") {
            onChange { it.copy(shareQuality = quality) }
          }
        }
      }
    }
  }
}

@Composable
private fun PrimaryColor(settings: AppSettings, dynamicColors: Boolean, onChange: ((AppSettings) -> AppSettings) -> Unit) {
  Column(Modifier.padding(vertical = 8.dp)) {
    Column(Modifier.padding(start = 18.dp, end = 14.dp)) {
      Text(tr(S.theme_setting_primary_color_title), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
      Text(tr(S.theme_setting_primary_color_subtitle), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (dynamicColors) SwitchRow(null, tr(S.theme_setting_system_primary_color_title), null, settings.dynamicColor, "dynamic") { on -> onChange { it.copy(dynamicColor = on) } }
    val chosen = settings.themeSettings.preset.takeUnless { dynamicColors && settings.dynamicColor }
    FlowRow(Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp).selectableGroup(), Arrangement.spacedBy(4.dp), Arrangement.spacedBy(4.dp)) {
      for (preset in ColorPreset.entries) Swatch(preset, preset == chosen) { onChange { it.copy(primaryColor = preset.name, dynamicColor = false) } }
    }
  }
}

/** Both of its colors: the light theme's above the dark one's. */
@Composable
private fun Swatch(preset: ColorPreset, selected: Boolean, onChoose: () -> Unit) {
  val haptics = LocalHaptics.current
  val name = tr(preset.label)
  Box(
    Modifier.size(56.dp).testTag("color:$preset").clip(CircleShape).selectable(selected, role = Role.RadioButton) {
      haptics.play(Haptic.Tick)
      onChoose()
    }.semantics { contentDescription = name }.then(if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier).padding(5.dp).clip(CircleShape),
    Alignment.Center,
  ) {
    val light = preset.scheme(dark = false).primary
    val dark = preset.scheme(dark = true).primary
    Canvas(Modifier.fillMaxSize()) {
      drawRect(light, size = Size(size.width, size.height / 2))
      drawRect(dark, Offset(0f, size.height / 2), Size(size.width, size.height / 2))
      if (selected) drawRect(Color.Black, alpha = .4f)
    }
    if (selected) Icon(Icons.Check, null, tint = Color.White)
  }
}

private val ColorPreset.label: StringKey
  get() = when (this) {
    ColorPreset.Indigo -> S.primary_color_indigo
    ColorPreset.DeepPurple -> S.primary_color_deep_purple
    ColorPreset.Pink -> S.primary_color_pink
    ColorPreset.Red -> S.primary_color_red
    ColorPreset.Orange -> S.primary_color_orange
    ColorPreset.Yellow -> S.primary_color_yellow
    ColorPreset.Lime -> S.primary_color_lime
    ColorPreset.Green -> S.primary_color_green
    ColorPreset.Cyan -> S.primary_color_cyan
    ColorPreset.SlateGray -> S.primary_color_slate_gray
  }
