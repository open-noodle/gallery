package de.opennoodle.gallery.feature.settings

import android.app.Activity
import android.net.Uri
import android.security.KeyChain
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.ClientCertificate
import de.opennoodle.gallery.core.api.CustomHeader
import de.opennoodle.gallery.core.api.ImageSettings
import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.ui.design.components.ActionRow
import de.opennoodle.gallery.ui.design.components.Notice
import de.opennoodle.gallery.ui.design.components.FormPage
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.GroupHeading
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.components.Sheet
import de.opennoodle.gallery.ui.design.components.StatusIcons
import de.opennoodle.gallery.ui.design.components.SwitchRow
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr

data class AdvancedState(
  val level: LogLevel,
  /** The one in use or about to be, to start from. */
  val server: String,
  val headers: Map<String, List<CustomHeader>>,
  val certificate: ClientCertificate?,
  val message: CertificateMessage? = null,
  val readOnly: Boolean = false,
  val troubleshooting: Boolean = false,
  val preferRemote: Boolean = false,
  val cache: CacheState = CacheState(),
  /** Device trash mirroring; null where Android cannot do it (before Android 12). */
  val mirror: MirrorSetting? = null,
  val bubble: BubbleSetting = BubbleSetting(),
)

/**
 * The camera bubble. [drawOverApps]: Android lets it show over other apps, without which it never shows. [usageAccess]: it can
 * tell camera apps from others that use a camera, such as a video call.
 */
data class BubbleSetting(val on: Boolean = false, val drawOverApps: Boolean = false, val usageAccess: Boolean = false)

/** [allowed]: the app may manage media, without which nothing moves. */
data class MirrorSetting(val on: Boolean, val allowed: Boolean)

/** What pictures may take of the disk, and what came of emptying it. */
data class CacheState(
  val thumbnails: Long = ImageSettings.CACHE_BYTES,
  val previews: Long = ImageSettings.CACHE_BYTES,
  val clearing: Boolean = false,
  /** As it is said: "12 MB". */
  val cleared: String? = null,
  val failed: Boolean = false,
)

enum class CertificateMessage { Imported, Invalid, Removed }

interface AdvancedActions {
  fun setLevel(level: LogLevel)

  /** Null for what is no address. */
  fun originOf(address: String): String?

  /** As much of it as may be kept: no password, no query. */
  fun saved(address: String): String
  fun openHeaders(origin: String)
  fun importCertificate(origin: String, file: Uri, password: String)
  fun useInstalledCertificate(origin: String, alias: String)
  fun removeCertificate()
  fun setReadOnly(on: Boolean)
  fun setTroubleshooting(on: Boolean)
  fun setPreferRemote(on: Boolean)
  fun setMirror(on: Boolean) = Unit

  /** Android's page where the app is allowed to manage media. */
  fun allowMediaManagement() = Unit
  fun setCameraBubble(on: Boolean) = Unit

  /** Android's page where the app is allowed to show over other apps. */
  fun allowDrawOverApps() = Unit

  /** Android's page where the app is given usage access. */
  fun allowUsageAccess() = Unit
  fun setCache(thumbnails: Long, previews: Long)
  fun clearImageCache()

  /** A size as people read it. */
  fun sizeOf(bytes: Long): String
}

@Composable
fun AdvancedScreen(state: AdvancedState, actions: AdvancedActions, onBack: (() -> Unit)?, modifier: Modifier = Modifier) {
  FormPage(modifier, tr(S.advanced), onBack) {
    Group {
      SwitchRow(null, tr(S.advanced_settings_troubleshooting_title), tr(S.advanced_settings_troubleshooting_subtitle), state.troubleshooting, "troubleshooting", onChange = actions::setTroubleshooting)
    }
    Column {
      GroupHeading(tr(S.advanced_settings_log_level_title, "level" to state.level.label()))
      Group(Modifier.selectableGroup()) {
        for (level in LogLevel.entries) Choice(level.label(), level == state.level, "level:$level") { actions.setLevel(level) }
      }
    }
    Group {
      SwitchRow(null, tr(S.advanced_settings_prefer_remote_title), tr(S.advanced_settings_prefer_remote_subtitle), state.preferRemote, "prefer-remote", onChange = actions::setPreferRemote)
    }
    state.mirror?.let { mirror -> Mirror(mirror, actions) }
    Bubble(state.bubble, actions)
    var server by rememberSaveable(stateSaver = Saver<String, String>({ actions.saved(it) }, { it })) { mutableStateOf(state.server) }
    val origin = actions.originOf(server)
    Text(tr(S.settings_server_only), style = MaterialTheme.typography.bodyMedium)
    OutlinedTextField(
      server, { server = it }, Modifier.fillMaxWidth().testTag("for-server"),
      label = { Text(tr(S.login_form_endpoint_url)) },
      isError = server.isNotBlank() && origin == null,
      singleLine = true,
      textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr),
      keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
    )
    Group {
      ActionRow(
        SettingsIcons.Tag, tr(S.headers_settings_tile_title) + state.headers[origin]?.let { " (${it.size})" }.orEmpty(), "headers", enabled = origin != null,
        trailing = { Icon(Icons.Forward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
      ) { origin?.let(actions::openHeaders) }
    }
    Certificate(state, origin, actions)
    Group {
      SwitchRow(null, tr(S.advanced_settings_readonly_mode_title), tr(S.advanced_settings_readonly_mode_subtitle), state.readOnly, "read-only-switch", onChange = actions::setReadOnly)
    }
    Cache(state.cache, actions)
  }
}

@Composable
private fun Mirror(mirror: MirrorSetting, actions: AdvancedActions) {
  Group {
    SwitchRow(null, tr(S.mirror_server_trash_title), tr(S.mirror_server_trash_subtitle), mirror.on, "mirror-trash", onChange = actions::setMirror)
    ActionRow(
      null, tr(S.manage_media_access_title), "media-management", sub = tr(if (mirror.allowed) S.allowed else S.not_allowed),
      trailing = { Icon(Icons.Forward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
    ) { actions.allowMediaManagement() }
  }
  if (mirror.on && !mirror.allowed) Notice(tr(S.mirror_server_trash_access), Modifier.testTag("mirror-access"))
}

@Composable
private fun Bubble(bubble: BubbleSetting, actions: AdvancedActions) {
  Group {
    SwitchRow(null, tr(S.camera_bubble_title), tr(S.camera_bubble_subtitle), bubble.on, "camera-bubble", onChange = actions::setCameraBubble)
    if (bubble.on) {
      ActionRow(
        null, tr(S.camera_bubble_draw_over_apps), "draw-over-apps", sub = tr(if (bubble.drawOverApps) S.allowed else S.not_allowed),
        trailing = { Icon(Icons.Forward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
      ) { actions.allowDrawOverApps() }
      ActionRow(
        null, tr(S.camera_bubble_usage_access), "usage-access", sub = tr(if (bubble.usageAccess) S.allowed else S.not_allowed),
        trailing = { Icon(Icons.Forward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
      ) { actions.allowUsageAccess() }
    }
  }
  if (bubble.on && !bubble.drawOverApps) Notice(tr(S.camera_bubble_draw_over_apps_hint), Modifier.testTag("draw-over-apps-hint"))
  else if (bubble.on && !bubble.usageAccess) Notice(tr(S.camera_bubble_usage_access_hint), Modifier.testTag("usage-access-hint"))
}

private val SIZES = listOf(256L shl 20, 512L shl 20, 1L shl 30, 2L shl 30, 4L shl 30)

@Composable
private fun Cache(cache: CacheState, actions: AdvancedActions) {
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    GroupHeading(tr(S.settings_cache))
    Sizes(tr(S.settings_cache_thumbnails), cache.thumbnails, "thumbnails", actions::sizeOf) { actions.setCache(it, cache.previews) }
    Sizes(tr(S.settings_cache_previews), cache.previews, "previews", actions::sizeOf) { actions.setCache(cache.thumbnails, it) }
    SecondButton(tr(S.advanced_settings_clear_image_cache), actions::clearImageCache, Modifier.padding(top = 8.dp).testTag("clear-image-cache"), enabled = !cache.clearing)
    when {
      cache.failed -> Problem(tr(S.advanced_settings_clear_image_cache_error), Modifier.testTag("image-cache"))
      cache.cleared != null -> Text(
        tr(S.advanced_settings_clear_image_cache_success, "size" to cache.cleared), Modifier.testTag("image-cache").semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium,
      )
    }
  }
}

@Composable
private fun Sizes(title: String, chosen: Long, tag: String, sizeOf: (Long) -> String, onChoose: (Long) -> Unit) {
  Text(title, style = MaterialTheme.typography.bodyLarge)
  FlowRow(Modifier.selectableGroup().testTag(tag), Arrangement.spacedBy(8.dp)) {
    for (size in SIZES) FilterChip(
      size == chosen, { onChoose(size) }, { Text(sizeOf(size)) }, Modifier.heightIn(min = 48.dp).testTag("$tag:$size").semantics { role = Role.RadioButton },
    )
  }
}

@Composable
private fun Certificate(state: AdvancedState, origin: String?, actions: AdvancedActions) {
  val activity: Activity? = LocalActivity.current
  var file by rememberSaveable { mutableStateOf<Uri?>(null) }
  val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file = it }
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    GroupHeading(tr(S.client_cert_title))
    Text(tr(S.client_cert_subtitle), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    state.certificate?.let { Text("${it.name}\n${it.origin}", Modifier.testTag("certificate"), style = MaterialTheme.typography.bodyLarge) }
    Group {
      ActionRow(SettingsIcons.Add, tr(S.client_cert_import), "import", enabled = origin != null) { open.launch(arrayOf("*/*")) }
      ActionRow(StatusIcons.Key, tr(S.settings_certificate_installed), "installed", enabled = origin != null) {
        // Answers on a thread of its own, with null when the user cancels.
        if (activity != null && origin != null) {
          val done = { alias: String? -> if (alias != null) actions.useInstalledCertificate(origin, alias) }
          KeyChain.choosePrivateKeyAlias(activity, { done(it) }, null, null, null, null)
        }
      }
      HorizontalDivider()
      ActionRow(SettingsIcons.Delete, tr(S.remove), "remove", enabled = state.certificate != null, danger = true, onClick = actions::removeCertificate)
    }
    state.message?.let {
      when (it) {
        CertificateMessage.Invalid -> Problem(tr(S.client_cert_invalid_msg), Modifier.testTag("message"))
        else -> Text(
          tr(if (it == CertificateMessage.Imported) S.client_cert_import_success_msg else S.client_cert_remove_msg),
          Modifier.testTag("message").semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium,
        )
      }
    }
  }
  file?.let { chosen ->
    CertificatePassword(
      onDone = {
        file = null
        origin?.let { server -> actions.importCertificate(server, chosen, it) }
      },
      onDismiss = { file = null },
    )
  }
}

/** Asked in a sheet: it is not a confirmation. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CertificatePassword(onDone: (String) -> Unit, onDismiss: () -> Unit) {
  var password by remember { mutableStateOf("") }
  Sheet(tr(S.client_cert_password_title), onDismiss, state = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    Text(tr(S.client_cert_password_message), style = MaterialTheme.typography.bodyMedium)
    OutlinedTextField(
      password, { password = it }, Modifier.fillMaxWidth().testTag("certificate-password"),
      label = { Text(tr(S.password)) },
      singleLine = true,
      visualTransformation = PasswordVisualTransformation(),
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
    )
    MainButton(tr(S.client_cert_import), { onDone(password) }, Modifier.testTag("confirm"))
    QuietButton(tr(S.cancel), "other", Modifier.fillMaxWidth(), onClick = onDismiss)
  }
}

/** Null when [header] can be sent. */
enum class HeaderProblem { Empty, Invalid;

  companion object {
    private val name = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")

    /** Both parts empty is a row not filled in, which is left out. */
    fun of(header: CustomHeader): HeaderProblem? = when {
      header.name.isBlank() && header.value.isBlank() -> null
      header.name.isBlank() || header.value.isBlank() -> Empty
      !name.matches(header.name.trim()) || header.value.trim().any { it !in ' '..'~' && it != '\t' } -> Invalid
      else -> null
    }

    /** What is kept: trimmed, complete, the last of a repeated name. */
    fun cleaned(headers: List<CustomHeader>): List<CustomHeader> =
      headers.filter { it.name.isNotBlank() && it.value.isNotBlank() }
        .map { CustomHeader(it.name.trim(), it.value.trim()) }
        .associateBy { it.name.lowercase() }.values.toList()
  }
}

@Composable
fun HeadersScreen(origin: String, headers: List<CustomHeader>, onSave: (List<CustomHeader>) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier) {
  // The values are secrets: the system keeps the names, and the values come from where they are sealed.
  val rows = rememberSaveable(
    saver = listSaver({ list -> list.map { it.name } }, { saved ->
      mutableStateListOf<CustomHeader>().apply { addAll(saved.map { name -> CustomHeader(name, headers.find { it.name == name }?.value.orEmpty()) }) }
    }),
  ) { mutableStateListOf<CustomHeader>().apply { addAll(headers.ifEmpty { listOf(CustomHeader("", "")) }) } }
  val problems = rows.map(HeaderProblem::of)
  FormPage(modifier, tr(S.headers_settings_tile_title), onBack) {
    Text(origin, Modifier.testTag("headers-for"), style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Ltr))
    rows.forEachIndexed { i, row ->
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
          HeaderField(row.name, tr(S.header_settings_header_name_input), "header-name:$i", null) { rows[i] = row.copy(name = it) }
          val problem = when (problems[i]) {
            HeaderProblem.Empty -> tr(S.header_settings_field_validator_msg)
            HeaderProblem.Invalid -> tr(S.settings_header_invalid)
            null -> null
          }
          HeaderField(row.value, tr(S.header_settings_header_value_input), "header-value:$i", problem) { rows[i] = row.copy(value = it) }
        }
        RoundButton(Icons.Close, tr(S.remove), "header-remove:$i", tint = MaterialTheme.colorScheme.error) { rows.removeAt(i) }
      }
    }
    QuietButton(tr(S.header_settings_add_header_tip), "header-add") { rows.add(CustomHeader("", "")) }
    MainButton(tr(S.save), { onSave(HeaderProblem.cleaned(rows)) }, Modifier.testTag("header-save"), problems.all { it == null })
  }
}

@Composable
private fun HeaderField(value: String, label: String, tag: String, problem: String?, onChange: (String) -> Unit) {
  OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth().testTag(tag),
    label = { Text(label) },
    isError = problem != null,
    supportingText = problem?.let { { Text(it) } },
    singleLine = true,
    textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr),
    keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false),
  )
}

/** A level in the words of the app's language: the enum's own names were English in every language. */
@Composable
internal fun LogLevel.label(): String = when (this) {
  LogLevel.Debug -> tr(S.log_level_debug)
  LogLevel.Info -> tr(S.info)
  LogLevel.Warning -> tr(S.warning)
  LogLevel.Error -> tr(S.error)
}
