package de.opennoodle.gallery.feature.settings

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import de.opennoodle.gallery.core.api.AddressCheck
import de.opennoodle.gallery.core.api.AddressSettings
import de.opennoodle.gallery.core.api.KnownAddress
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.FormPage
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Notice
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import kotlin.math.roundToInt

/** What Android lets the app know of the Wi-Fi. The name is part of the precise location. */
data class WifiAccess(val inFront: Boolean, val always: Boolean, val locationOn: Boolean = true)

data class NetworkingState(
  val link: ServerLink?,
  val addresses: AddressSettings,
  val checks: Map<Int, AddressCheck>,
  val access: WifiAccess,
  /** The name of the Wi-Fi could not be read when it was asked for. */
  val nameFailed: Boolean = false,
)

interface NetworkingActions {
  fun setEnabled(on: Boolean)
  fun disclose()

  /** A permission was answered. */
  fun refreshAccess()
  fun openAppSettings()
  fun openLocationSettings()
  fun setWifi(name: String)
  fun isAddress(text: String): Boolean
  fun savable(text: String): String
  fun setLocal(text: String?)
  fun addExternal(text: String)
  fun changeExternal(id: Int, text: String)
  fun removeExternal(id: Int)
  fun moveExternal(id: Int, to: Int)
  fun check(id: Int, yes: AddressCheck.Question?)
  fun openHeaders(id: Int)
  fun useCurrent()
}

private enum class Step { None, InFront, Always, AlwaysInSettings }

/** Which dialog is open: an address by its id, a new one, the local one, or the name of the Wi-Fi. */
private const val CLOSED = "closed"
private const val WIFI = "wifi"
private const val LOCAL = "local"
private const val NEW = "new"

@Composable
fun NetworkingScreen(state: NetworkingState, actions: NetworkingActions, onBack: (() -> Unit)?, modifier: Modifier = Modifier) {
  val (link, addresses, checks, access) = state
  var step by rememberSaveable { mutableStateOf(Step.None) }
  var open by rememberSaveable { mutableStateOf(CLOSED) }
  // Only what the user asked for opens a question.
  var asking by rememberSaveable { mutableStateOf<Int?>(null) }
  val disclosure = rememberDisclosure(addresses.disclosed, access, step, { step = it }, actions)
  val on = addresses.enabled
  FormPage(modifier, tr(S.networking_settings), onBack) {
    Group(tr(S.current_server_address), if (link?.address?.startsWith("https") == true) Icons.Server else Icons.Warning) { Current(link) }
    Column {
      Toggle(tr(S.automatic_endpoint_switching_title), on, "switching", tr(S.automatic_endpoint_switching_subtitle)) { enabled ->
        actions.setEnabled(enabled)
        if (enabled) disclosure.begin()
      }
      if (on) Reading(addresses.disclosed, access, disclosure::begin, actions)
    }
    Group(tr(S.local_network), SettingsIcons.Home) {
      Explanation(tr(S.local_network_sheet_info))
      Value(SettingsIcons.Wifi, tr(S.wifi_name), addresses.wifi ?: tr(S.enter_wifi_name), addresses.wifi != null, on, "wifi-name") { open = WIFI }
      val local = addresses.local
      if (local == null) {
        Value(Icons.Server, tr(S.server_endpoint), tr(S.login_form_endpoint_hint), false, on, "local-address") { open = LOCAL }
      } else {
        Address(local, checks[local.id], on, Modifier.testTag("local-address"), { open = LOCAL }) {
          asking = local.id
          actions.check(local.id, null)
        }
      }
      OutlinedButton(
        { if (addresses.disclosed) actions.useCurrent() else disclosure.begin() },
        Modifier.fillMaxWidth().padding(16.dp).heightIn(min = 48.dp).testTag("use-current"), enabled = on,
      ) { Text(tr(S.use_current_connection)) }
      if (state.nameFailed) Problem(tr(S.get_wifiname_error), Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp))
    }
    Group(tr(S.external_network), Icons.Server) {
      Explanation(tr(S.external_network_sheet_info) + "\n\n" + tr(S.settings_switching_fallback))
      External(addresses.external, checks, on, { open = "$it" }, {
        asking = it
        actions.check(it, null)
      }, actions::moveExternal)
      OutlinedButton({ open = NEW }, Modifier.fillMaxWidth().padding(16.dp).heightIn(min = 48.dp).testTag("add-address"), enabled = on) {
        Icon(SettingsIcons.Add, null, Modifier.padding(end = 8.dp))
        Text(tr(S.add_endpoint))
      }
    }
  }
  disclosure.Dialogs()
  Edit(open, addresses, actions, { asking = it }) { open = CLOSED }
  (asking?.let { checks[it] } as? AddressCheck.Question)?.let { question ->
    val id = asking!!
    val yes = { actions.check(id, question) }
    when (question) {
      is AddressCheck.PlainHttp -> Confirm(tr(S.connect_http_title), tr(S.connect_http_warning, "server" to question.server), tr(S.`continue`), yes, { asking = null })
      is AddressCheck.Redirect -> Confirm(tr(S.warning), tr(S.connect_redirect, "from" to question.from, "to" to question.to), tr(S.`continue`), yes, { asking = null })
    }
  }
}

@Composable
private fun Group(title: String, icon: ImageVector, content: @Composable () -> Unit) {
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Row(Modifier.semantics(mergeDescendants = true) { heading() }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
      Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
      Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    }
    Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.large, MaterialTheme.colorScheme.surfaceContainerLow) { Column { content() } }
  }
}

@Composable
private fun Explanation(text: String) = Text(
  text, Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
private fun Current(link: ServerLink?) {
  val (icon, text) = when {
    link == null -> SettingsIcons.NotKnown to null
    link.offline -> SettingsIcons.Problem to tr(S.offline)
    link.notThisServer -> SettingsIcons.Problem to tr(S.connect_other_server)
    link.unverifiedNetwork != null -> SettingsIcons.Problem to tr(S.settings_address_new_network)
    link.isAvailable -> SettingsIcons.Good to null
    else -> SettingsIcons.Problem to tr(S.server_offline)
  }
  Row(
    Modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }.testTag("current-address").padding(16.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
  ) {
    Icon(icon, null, tint = if (text == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
    Column(Modifier.weight(1f)) {
      Text(link?.address ?: "--", style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr))
      text?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
  }
}

/** Why it does not switch, or not always, and what helps. */
@Composable
private fun Reading(disclosed: Boolean, access: WifiAccess, onAllow: () -> Unit, actions: NetworkingActions) {
  val (text, tag, label, help) = when {
    !disclosed || !access.inFront -> Help(tr(S.settings_switching_inactive), "allow-wifi", tr(S.grant_permission), onAllow)
    !access.locationOn -> Help(tr(S.settings_switching_location_off), "location-settings", tr(S.settings), actions::openLocationSettings)
    !access.always -> Help(tr(S.settings_switching_in_front), "allow-always", tr(S.grant_permission), onAllow)
    else -> return
  }
  Notice(text, Modifier.padding(top = 8.dp).testTag("not-switching"), warning = !disclosed || !access.inFront)
  TextButton(help, Modifier.heightIn(min = 48.dp).testTag(tag)) { Text(label) }
}

private data class Help(val text: String, val tag: String, val label: String, val act: () -> Unit)

@Composable
private fun Value(icon: ImageVector, title: String, value: String, isSet: Boolean, enabled: Boolean, tag: String, onEdit: () -> Unit) {
  Row(
    Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(enabled, tr(S.edit), Role.Button, onClick = onEdit).testTag(tag).padding(horizontal = 16.dp, vertical = 10.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
  ) {
    Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Column(Modifier.weight(1f)) {
      Text(title, style = MaterialTheme.typography.bodyLarge)
      Text(value, style = MaterialTheme.typography.bodyMedium, color = if (isSet && enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}

@Composable
private fun textOf(check: AddressCheck): String = tr(
  when (check) {
    AddressCheck.Unchecked, is AddressCheck.Question -> S.settings_address_unchecked
    AddressCheck.Checking -> S.settings_address_checking
    AddressCheck.Works -> S.settings_address_works
    AddressCheck.Unreachable -> S.settings_address_unreachable
    AddressCheck.Handshake -> S.connect_handshake
    AddressCheck.NotAServer -> S.connect_not_a_server
    AddressCheck.AnotherServer -> S.connect_other_server
    AddressCheck.NewNetwork -> S.settings_address_new_network
  },
)

@Composable
private fun Address(
  one: KnownAddress, known: AddressCheck?, enabled: Boolean, modifier: Modifier, onEdit: () -> Unit, trailing: @Composable () -> Unit = { }, onCheck: () -> Unit,
) {
  val check = known ?: AddressCheck.Unchecked
  val colors = MaterialTheme.colorScheme
  Row(
    modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(enabled, tr(S.edit), Role.Button, onClick = onEdit).padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
  ) {
    Box(Modifier.size(24.dp), Alignment.Center) {
      when (check) {
        AddressCheck.Checking -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        AddressCheck.Works -> Icon(SettingsIcons.Good, null, tint = if (enabled) colors.primary else colors.onSurfaceVariant)
        AddressCheck.Unchecked, AddressCheck.NewNetwork, is AddressCheck.Question -> Icon(SettingsIcons.NotKnown, null, tint = colors.onSurfaceVariant)
        else -> Icon(SettingsIcons.Problem, null, tint = if (enabled) colors.error else colors.onSurfaceVariant)
      }
    }
    Column(Modifier.weight(1f)) {
      Text(one.address, style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr))
      Text(
        textOf(check), Modifier.testTag("check-result:${one.id}").semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
      )
      if (check !is AddressCheck.Checking) TextButton(
        onCheck, Modifier.heightIn(min = 48.dp).testTag("check:${one.id}"), enabled = enabled, contentPadding = PaddingValues(end = 12.dp, top = 8.dp, bottom = 8.dp),
      ) { Text(tr(S.settings_address_check)) }
    }
    trailing()
  }
}

/** In the order they are tried. Dragged by their handles; TalkBack has actions for the same. */
@Composable
private fun External(
  addresses: List<KnownAddress>, checks: Map<Int, AddressCheck>, enabled: Boolean, onEdit: (Int) -> Unit, onCheck: (Int) -> Unit, onMove: (Int, Int) -> Unit,
) {
  var dragged by remember { mutableStateOf<Int?>(null) }
  var offset by remember { mutableFloatStateOf(0f) }
  var height by remember { mutableIntStateOf(1) }
  val haptics = LocalHaptics.current
  val up = tr(S.settings_address_up)
  val down = tr(S.settings_address_down)
  val movable = enabled && addresses.size > 1
  for ((i, one) in addresses.withIndex()) {
    val place by rememberUpdatedState(i)
    val last by rememberUpdatedState(addresses.lastIndex)
    val move by rememberUpdatedState(onMove)
    Address(
      one, checks[one.id], enabled,
      Modifier.testTag("address:${one.id}").zIndex(if (dragged == one.id) 1f else 0f).graphicsLayer { if (dragged == one.id) translationY = offset }
        .onSizeChanged { height = it.height }.semantics {
          if (movable) customActions = buildList {
            if (i > 0) add(CustomAccessibilityAction(up) { onMove(one.id, i - 1); true })
            if (i < addresses.lastIndex) add(CustomAccessibilityAction(down) { onMove(one.id, i + 1); true })
          }
        },
      { onEdit(one.id) },
      trailing = {
        if (movable) Box(
          Modifier.size(48.dp).testTag("drag:${one.id}").pointerInput(one.id) {
            detectVerticalDragGestures(
              onDragStart = {
                dragged = one.id
                offset = 0f
                haptics.play(Haptic.Tick)
              },
              onDragEnd = {
                val to = (place + (offset / height).roundToInt()).coerceIn(0, last)
                if (to != place) move(one.id, to)
                dragged = null
              },
              onDragCancel = { dragged = null },
            ) { change, amount ->
              change.consume()
              offset += amount
            }
          },
          Alignment.Center,
        ) { Icon(SettingsIcons.Drag, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
      },
    ) { onCheck(one.id) }
  }
}

@Composable
private fun Edit(open: String, addresses: AddressSettings, actions: NetworkingActions, onAsk: (Int?) -> Unit, onClose: () -> Unit) {
  when (open) {
    CLOSED -> return
    WIFI -> TextDialog(tr(S.wifi_name), addresses.wifi.orEmpty(), tr(S.your_wifi_name), isAddress = false, { true }, { it }, { actions.setWifi(it); onClose() }, onClose)
    LOCAL -> {
      val local = addresses.local
      AddressDialog(tr(S.server_endpoint), local, actions, { onAsk(null); actions.setLocal(it); onClose() }, { actions.setLocal(null); onClose() }, onClose)
    }
    NEW -> AddressDialog(tr(S.add_endpoint), null, actions, { onAsk(null); actions.addExternal(it); onClose() }, { }, onClose)
    else -> {
      val one = addresses.external.firstOrNull { "${it.id}" == open }
      if (one == null) LaunchedEffect(open) { onClose() }
      else AddressDialog(tr(S.server_endpoint), one, actions, { onAsk(null); actions.changeExternal(one.id, it); onClose() }, { actions.removeExternal(one.id); onClose() }, onClose)
    }
  }
}

@Composable
private fun AddressDialog(title: String, one: KnownAddress?, actions: NetworkingActions, onSave: (String) -> Unit, onRemove: () -> Unit, onClose: () -> Unit) = TextDialog(
  title, one?.address.orEmpty(), tr(S.login_form_endpoint_hint), isAddress = true, actions::isAddress, actions::savable, onSave, onClose,
) {
  if (one != null) FlowRow {
    TextButton(onRemove, Modifier.heightIn(min = 48.dp).testTag("remove-address")) { Text(tr(S.remove), color = MaterialTheme.colorScheme.error) }
    TextButton(
      {
        onClose()
        actions.openHeaders(one.id)
      },
      Modifier.heightIn(min = 48.dp).testTag("address-headers"),
    ) { Text(tr(S.headers_settings_tile_title)) }
  }
}

/** [savable]: as much of the text as the system may keep while the app is gone. */
@Composable
private fun TextDialog(
  title: String, value: String, hint: String, isAddress: Boolean, isValid: (String) -> Boolean, savable: (String) -> String, onSave: (String) -> Unit, onClose: () -> Unit,
  more: @Composable () -> Unit = { },
) {
  var text by rememberSaveable(stateSaver = Saver<String, String>({ savable(it) }, { it })) { mutableStateOf(value) }
  val valid = isValid(text)
  AlertDialog(
    onDismissRequest = onClose,
    modifier = Modifier.semantics { testTagsAsResourceId = true },
    title = { Text(title) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val style = MaterialTheme.typography.bodyLarge
        OutlinedTextField(
          text, { text = it }, Modifier.fillMaxWidth().testTag("dialog-text"),
          placeholder = { Text(hint) },
          isError = text.isNotBlank() && !valid,
          supportingText = if (text.isNotBlank() && !valid) ({ Text(tr(S.validate_endpoint_error)) }) else null,
          singleLine = true,
          textStyle = if (isAddress) style.copy(textDirection = TextDirection.Ltr) else style,
          keyboardOptions = KeyboardOptions(
            KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = if (isAddress) KeyboardType.Uri else KeyboardType.Text,
          ),
        )
        more()
      }
    },
    confirmButton = { TextButton({ onSave(text) }, Modifier.testTag("save"), enabled = valid) { Text(tr(S.save)) } },
    dismissButton = { TextButton(onClose, Modifier.testTag("cancel")) { Text(tr(S.cancel)) } },
  )
}

private class Disclosure(
  private val disclosed: Boolean,
  private val access: WifiAccess,
  private val step: Step,
  private val go: (Step) -> Unit,
  private val actions: NetworkingActions,
  private val askInFront: () -> Unit,
  private val askAlways: () -> Unit,
) {
  fun begin() {
    if (!disclosed || !access.inFront) go(Step.InFront) else if (!access.always) go(Step.Always)
  }

  @Composable
  fun Dialogs() {
    when (step) {
      Step.None, Step.AlwaysInSettings -> Unit
      Step.InFront -> Confirm(
        tr(S.location_permission), tr(S.location_permission_content), tr(S.grant_permission),
        { if (access.inFront) afterInFront() else askInFront() }, { go(Step.None) },
      )
      Step.Always -> Confirm(
        tr(S.background_location_permission), tr(S.background_location_permission_content), tr(S.grant_permission),
        { if (access.always) agreed() else askAlways() }, { go(Step.None) },
      )
    }
  }

  fun afterInFront() = if (disclosed && access.always) go(Step.None) else go(Step.Always)

  fun agreed() {
    actions.disclose()
    go(Step.None)
  }
}

/**
 * What the app reads and why, before Android asks (`networking_settings_test.dart`): first while it is open, then always, which
 * Android 11 and later grant on a page of their settings. Consent is both; what Android grants without it counts for nothing.
 */
@Composable
private fun rememberDisclosure(disclosed: Boolean, access: WifiAccess, step: Step, go: (Step) -> Unit, actions: NetworkingActions): Disclosure {
  val current by rememberUpdatedState(access)
  val always = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    actions.refreshAccess()
    if (granted) {
      actions.disclose()
      go(Step.None)
    } else {
      go(Step.AlwaysInSettings)
      actions.openAppSettings()
    }
  }
  val inFront = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
    actions.refreshAccess()
    when {
      answers[Manifest.permission.ACCESS_FINE_LOCATION] != true -> go(Step.None)
      disclosed && current.always -> go(Step.None)
      else -> go(Step.Always)
    }
  }
  LaunchedEffect(step, access.always) {
    // Granted on the way through Android's settings, after agreeing to it here.
    if (step == Step.AlwaysInSettings && access.always) {
      actions.disclose()
      go(Step.None)
    }
  }
  return Disclosure(
    disclosed, access, step, go, actions,
    { inFront.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) },
    { always.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) },
  )
}
