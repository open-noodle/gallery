package de.opennoodle.gallery.feature.viewer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.CastPhase
import de.opennoodle.gallery.core.api.CastPlayer
import de.opennoodle.gallery.core.api.CastReceiver
import de.opennoodle.gallery.core.api.CastState
import de.opennoodle.gallery.core.api.Casting
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.ui.design.components.LoadingSpinner
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.components.Sheet
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * The screens on this network, the one connected first (`cast_dialog.dart`): a tap connects, or disconnects the one connected.
 * Without the server nothing can be cast, which it says instead of searching.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CastDialog(casting: Casting, online: Boolean, onDismiss: () -> Unit) {
  val scope = rememberCoroutineScope()
  val state by casting.state.collectAsStateWithLifecycle()
  var found by remember { mutableStateOf<List<CastReceiver>?>(null) }
  var failed by remember { mutableStateOf(false) }
  var search by remember { mutableIntStateOf(0) }
  LaunchedEffect(online, search) {
    if (!online) return@LaunchedEffect
    failed = false
    found = try {
      casting.discover()
    } catch (e: CancellationException) {
      throw e
    } catch (_: AppException) {
      failed = true
      emptyList()
    }
  }
  Sheet(tr(S.cast), onDismiss, Modifier.testTag("cast-dialog")) {
    Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
      val list = found
      when {
        !online && !state.isConnected -> Text(tr(S.cast_needs_server), Modifier.testTag("cast-offline"))
        list == null -> {
          val loading = tr(S.loading)
          LoadingSpinner(Modifier.height(72.dp).testTag("cast-searching").semantics(mergeDescendants = true) { contentDescription = loading })
        }
        else -> Receivers(list, state, failed) { receiver ->
          scope.launch {
            if (state.receiver?.id == receiver.id && state.phase != CastPhase.Idle) casting.disconnect() else casting.connect(receiver)
          }
        }
      }
      state.error?.takeIf { state.phase == CastPhase.Idle }?.let {
        Problem(tr(S.cast_connect_failed, "name" to state.receiver?.name.orEmpty()), Modifier.padding(top = 12.dp))
      }
    }
    if (state.phase != CastPhase.Idle) SecondButton(tr(S.stop_casting), { scope.launch { casting.disconnect() } }, Modifier.testTag("cast-stop"))
    if (online && found != null) SecondButton(tr(S.refresh), { found = null; search++ }, Modifier.testTag("cast-search"))
    QuietButton(tr(S.close), "cast-close", Modifier.fillMaxWidth(), onClick = onDismiss)
  }
}

@Composable
private fun Receivers(found: List<CastReceiver>, state: CastState, failed: Boolean, onPick: (CastReceiver) -> Unit) {
  val current = state.receiver?.takeIf { state.phase != CastPhase.Idle }
  // The connected one stays in the list when a later search missed it.
  val all = (listOfNotNull(current) + found).distinctBy { it.id }
  if (all.isEmpty()) {
    Text(tr(if (failed) S.error_title else S.no_cast_devices_found), Modifier.testTag("cast-none"))
    return
  }
  val (connected, others) = all.partition { it.id == current?.id }
  Column(Modifier.selectableGroup()) {
    if (connected.isNotEmpty()) {
      Heading(tr(S.connected_device))
      for (one in connected) Receiver(one, state.phase, onPick)
    }
    if (others.isNotEmpty()) {
      Heading(tr(S.discovered_devices))
      for (one in others) Receiver(one, null, onPick)
    }
  }
}

@Composable
private fun Heading(text: String) = Text(text, Modifier.padding(vertical = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium)

@Composable
private fun Receiver(receiver: CastReceiver, phase: CastPhase?, onPick: (CastReceiver) -> Unit) {
  val connected = phase == CastPhase.Connected
  val color = if (phase != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
  val connecting = tr(S.cast_connecting)
  Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).selectable(connected, role = Role.Button) { onPick(receiver) }
      .testTag("cast-receiver:${receiver.id}").padding(vertical = 8.dp)
      .semantics { if (phase == CastPhase.Connecting) stateDescription = connecting },
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
  ) {
    Icon(if (connected) ViewerIcons.CastConnected else ViewerIcons.Cast, null, tint = color)
    // A name is the receiver's own, whatever it says.
    Text(de.opennoodle.gallery.core.model.ServerText.line(receiver.name), Modifier.weight(1f), color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
    when (phase) {
      CastPhase.Connected -> Icon(ViewerIcons.Check, null, tint = color)
      CastPhase.Connecting -> CircularProgressIndicator(Modifier.size(24.dp))
      else -> Unit
    }
  }
}

/** A video on the television: play or pause it there, and where it is (`video_controls.dart` while casting). */
@Composable
internal fun CastControls(casting: Casting, state: CastState) {
  Row(Modifier.widthIn(max = 620.dp).fillMaxWidth().padding(horizontal = 14.dp).testTag("cast-controls"), verticalAlignment = Alignment.CenterVertically) {
    val playing = state.player == CastPlayer.Playing || state.player == CastPlayer.Buffering
    RoundButton(if (playing) ViewerIcons.Pause else ViewerIcons.Play, tr(if (playing) S.pause else S.play), "cast-play", tint = OnPhoto.content) { casting.play(!playing) }
    val length = state.durationMs.coerceAtLeast(1)
    Canvas(
      Modifier.weight(1f).padding(horizontal = 12.dp).height(40.dp).testTag("cast-seek")
        .semantics {
          progressBarRangeInfo = ProgressBarRangeInfo(state.positionMs.toFloat(), 0f..length.toFloat())
          setProgress { casting.seek(it.toLong()); true }
        }
        .pointerInput(casting, length) { detectTapGestures { casting.seek((length * (it.x / size.width).coerceIn(0f, 1f)).toLong()) } },
    ) {
      val y = size.height / 2
      val x = size.width * (state.positionMs / length.toFloat()).coerceIn(0f, 1f)
      val thick = 4.dp.toPx()
      drawLine(OnPhoto.content.copy(.3f), Offset(0f, y), Offset(size.width, y), thick, StrokeCap.Round)
      drawLine(OnPhoto.content, Offset(0f, y), Offset(x, y), thick, StrokeCap.Round)
    }
    Icon(ViewerIcons.CastConnected, null, tint = OnPhoto.content)
  }
}
