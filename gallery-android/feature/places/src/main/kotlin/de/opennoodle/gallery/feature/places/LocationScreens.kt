package de.opennoodle.gallery.feature.places

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.Notice
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.components.Sheet
import de.opennoodle.gallery.ui.design.components.ToastHost
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.map.MapContent
import de.opennoodle.gallery.ui.map.MapEngine
import de.opennoodle.gallery.ui.map.MapListener
import de.opennoodle.gallery.ui.map.MapPosition
import de.opennoodle.gallery.ui.map.MapState
import de.opennoodle.gallery.ui.map.rememberMapState
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import kotlinx.coroutines.launch

/** What choosing a place on a map needs, put together once by the app. */
@Stable
class MapKit(val engine: MapEngine, val whereabouts: Whereabouts, val wasAsked: () -> Boolean, val onAsked: () -> Unit)

private val PointSaver = Saver<GeoPoint?, List<Double>>(save = { it?.let { p -> listOf(p.latitude, p.longitude) }.orEmpty() }, restore = { if (it.size == 2) GeoPoint(it[0], it[1]) else null })

private val DraftSaver = Saver<LocationDraft, List<String>>(
  save = { draft -> listOf(draft.latitude, draft.longitude) + draft.of?.let { listOf(it.latitude.toString(), it.longitude.toString()) }.orEmpty() },
  restore = { LocationDraft(it[0], it[1], if (it.size == 4) GeoPoint(it[2].toDouble(), it[3].toDouble()) else null) },
)

/**
 * Where [assets] were taken, for a viewer or a selection to open: they are the viewer's own, as `eligibility` gave them for
 * `EditLocation`. [onDone] comes with what the server did, once it has done something; a selection then keeps what failed. Who
 * opens this says `edit_location_action_prompt`.
 */
@Composable
fun EditLocation(assets: List<RemoteId>, edits: LocationEdits, kit: MapKit, server: MapServer, onDone: (MutationResult) -> Unit, onClose: () -> Unit) {
  var isKnown by rememberSaveable { mutableStateOf(false) }
  var start by rememberSaveable(stateSaver = PointSaver) { mutableStateOf<GeoPoint?>(null) }
  LaunchedEffect(Unit) {
    if (isKnown) return@LaunchedEffect
    start = edits.known(assets)
    isKnown = true
  }
  if (!isKnown) return
  LocationDialog(
    start, kit, server,
    save = { at ->
      val result = edits.save(assets, at)
      if (result.done.isEmpty()) false else {
        onDone(result)
        true
      }
    },
    onClose,
  )
}

/** [save] says whether it was done. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocationDialog(start: GeoPoint?, kit: MapKit, server: MapServer, save: suspend (GeoPoint) -> Boolean, onClose: () -> Unit) {
  var draft by rememberSaveable(stateSaver = DraftSaver) { mutableStateOf(LocationDraft.of(start)) }
  var asked by rememberSaveable { mutableStateOf(false) }
  var onMap by rememberSaveable { mutableStateOf(false) }
  var busy by remember { mutableStateOf(false) }
  var failed by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  val haptics = LocalHaptics.current
  val focus = LocalFocusManager.current
  val done: () -> Unit = {
    asked = true
    val at = draft.point
    if (at != null && !busy && server.isOnline) {
      busy = true
      failed = false
      scope.launch {
        failed = !save(at)
        busy = false
        if (!failed) onClose() else haptics.play(Haptic.Reject)
      }
    }
  }
  Sheet(tr(S.edit_location_dialog_title), onClose, state = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
      if (!server.isOff) SecondButton(
        tr(S.location_picker_choose_on_map), { onMap = true }, Modifier.testTag("choose-on-map"), enabled = !busy, icon = PlacesIcons.Map,
      )
      Coordinate(
        draft.latitude, { draft = draft.copy(latitude = it) }, tr(S.latitude), tr(S.location_picker_latitude_hint),
        tr(S.location_picker_latitude_error).takeIf { asked && draft.latitudeValue == null }, "latitude", !busy, ImeAction.Next,
      ) { focus.moveFocus(FocusDirection.Down) }
      Coordinate(
        draft.longitude, { draft = draft.copy(longitude = it) }, tr(S.longitude), tr(S.location_picker_longitude_hint),
        tr(S.location_picker_longitude_error).takeIf { asked && draft.longitudeValue == null }, "longitude", !busy, ImeAction.Done,
      ) { focus.clearFocus() }
      if (!server.isOnline) Notice(tr(S.offline), Modifier.testTag("offline"))
      if (failed) Problem(tr(S.errors_unable_to_update_location))
      MainButton(tr(S.action_common_update), done, Modifier.padding(top = 4.dp).testTag("update"), enabled = server.isOnline, busy = busy)
      QuietButton(tr(S.cancel), "cancel", Modifier.fillMaxWidth(), onClick = onClose)
    }
  }
  // Kept here: what a dialog keeps by itself is its own window's.
  if (onMap) {
    val pick = rememberPick(draft.point)
    // design: a map to choose on needs the whole screen
    Dialog({ onMap = false }, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
      LocationPicker(
        pick, kit, server,
        onChosen = {
          draft = LocationDraft.of(it)
          onMap = false
        },
        onClose = { onMap = false },
      )
    }
  }
}

/** What is chosen on a map, and where that map is. */
@Stable
class Pick internal constructor(chosen: MutableState<GeoPoint?>, internal val map: MapState) {
  var chosen: GeoPoint? by chosen
}

@Composable
fun rememberPick(start: GeoPoint?): Pick {
  val chosen = rememberSaveable(stateSaver = PointSaver) { mutableStateOf(start) }
  val map = rememberMapState(if (start == null) MapPosition(GeoPoint(0.0, 0.0), 1.0) else MapPosition(start, PICK_ZOOM))
  return remember(chosen, map) { Pick(chosen, map) }
}

@Composable
private fun Coordinate(text: String, onChange: (String) -> Unit, label: String, hint: String, error: String?, tag: String, enabled: Boolean, action: ImeAction, onAction: () -> Unit) {
  OutlinedTextField(
    text, onChange, Modifier.fillMaxWidth().testTag(tag), enabled = enabled, label = { Text(label) }, placeholder = { Text(hint) }, isError = error != null,
    supportingText = error?.let { { Text(it) } }, singleLine = true,
    // The decimal keyboard of some phones has no minus.
    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Text, imeAction = action),
    keyboardActions = KeyboardActions { onAction() },
  )
}

/** A map on which a tap is a place. */
@Composable
fun LocationPicker(pick: Pick, kit: MapKit, server: MapServer, onChosen: (GeoPoint) -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
  var chosen by pick::chosen
  val map = pick.map
  val messages = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()
  val haptics = LocalHaptics.current
  val unknown = tr(S.map_cannot_get_user_location)
  val locating = rememberLocating(kit.whereabouts, kit.wasAsked, kit.onAsked) { at ->
    if (at == null) scope.launch { messages.showSnackbar(unknown) }
    else {
      chosen = at
      map.moveTo(MapPosition(at, PICK_ZOOM))
    }
  }
  val listener = remember(map) {
    object : MapListener {
      override fun onTap(at: GeoPoint) {
        chosen = at
        haptics.play(Haptic.Tick)
        map.moveTo(MapPosition(at, map.position?.zoom ?: PICK_ZOOM))
      }
    }
  }
  val content = remember(chosen) { MapContent(pin = chosen) }
  Surface(modifier.fillMaxSize().semantics { testTagsAsResourceId = true }, color = MaterialTheme.colorScheme.surface) {
    Box {
      Column {
        Box(Modifier.weight(1f).fillMaxWidth().clip(MaterialTheme.shapes.large.copy(topStart = CornerSize(0.dp), topEnd = CornerSize(0.dp)))) {
          val label = tr(S.map)
          Box(Modifier.fillMaxSize().testTag("picker-map").semantics { contentDescription = label }) {
            kit.engine.Map(map, server.look(isSystemInDarkTheme()), content, listener, Modifier.fillMaxSize(), PaddingValues(), true)
          }
          FloatingButton(
            Icons.Close, tr(S.close), "picker-close",
            Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(12.dp), onClick = onClose,
          )
          Credits(map, Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp, start = 36.dp, end = 36.dp))
        }
        Column(
          Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)).fillMaxWidth().padding(16.dp),
          Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally,
        ) {
          Row(Modifier.testTag("picked").semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Icon(PlacesIcons.Globe, null, Modifier.size(18.dp))
            Text(chosen?.let(LocationDraft::shown) ?: tr(S.map_tap_to_choose), style = MaterialTheme.typography.titleMedium)
          }
          Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            MainButton(tr(S.map_location_picker_page_use_location), { chosen?.let(onChosen) }, Modifier.weight(1f).testTag("use-location"), enabled = chosen != null)
            FloatingButton(PlacesIcons.Here, tr(S.map_my_location), "picker-here", enabled = !locating.isBusy) { locating.begin() }
          }
        }
      }
      ToastHost(messages, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)))
    }
  }
}

private const val PICK_ZOOM = 12.0
