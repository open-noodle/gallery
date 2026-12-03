package de.opennoodle.gallery.feature.actions

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.AssetAction
import de.opennoodle.gallery.core.api.DisabledReason
import de.opennoodle.gallery.core.api.Eligibility
import de.opennoodle.gallery.core.api.SelectionState
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring

/** At most this many on the bar; the rest, and all of them with their names, in the sheet. */
private const val ON_BAR = 4

/**
 * Everything of a selection's actions on a page: the bar in place of the dock, its sheet, its questions and what is said afterwards. A
 * page puts it into a box over its photos. [bottom]: what the dock covers when it comes back, so that messages stay above it. [messages]
 * may be shared with what other slices say.
 */
@Composable
fun BoxScope.SelectionActionsLayer(
  actions: SelectionActions, bottom: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier,
  messages: androidx.compose.material3.SnackbarHostState = remember { androidx.compose.material3.SnackbarHostState() },
) {
  val selected by actions.selection.state.collectAsStateWithLifecycle()
  ActionMessages(actions, messages)
  SelectionBar(actions, Modifier.align(Alignment.BottomCenter).then(modifier))
  ActionQuestions(actions)
  androidx.compose.material3.SnackbarHost(
    messages,
    Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = if (selected.isEmpty) bottom else BAR_HEIGHT).testTag("action-messages"),
  )
}

private val BAR_HEIGHT = 96.dp

/** Slides in while something is selected. Holds what it showed while it leaves. */
@Composable
fun SelectionBar(actions: SelectionActions, modifier: Modifier = Modifier) {
  val selected by actions.selection.state.collectAsStateWithLifecycle()
  val offered by actions.offered.collectAsStateWithLifecycle()
  val busy by actions.busy.collectAsStateWithLifecycle()
  val policy = LocalMotionPolicy.current
  var sheet by rememberSaveable { mutableStateOf(false) }
  val kept = remember { arrayOf<Pair<SelectionState, List<Pair<AssetAction, Eligibility>>>?>(null) }
  if (!selected.isEmpty) kept[0] = selected to (offered ?: kept[0]?.second.orEmpty())
  AnimatedVisibility(
    !selected.isEmpty, modifier,
    enter = slideInVertically(policy.movement(Spring.ChromeIn)) { it } + fadeIn(policy.fade()),
    exit = slideOutVertically(policy.movement(Spring.ChromeOut)) { it } + fadeOut(policy.fade()),
  ) {
    val (state, shown) = kept[0] ?: return@AnimatedVisibility
    Bar(actions, state, shown, offered == null, busy) { sheet = true }
  }
  if (sheet && !selected.isEmpty) Sheet(actions, selected, offered.orEmpty(), busy) { sheet = false }
  else if (sheet) sheet = false
}

@Composable
private fun Bar(
  actions: SelectionActions, selected: SelectionState, offered: List<Pair<AssetAction, Eligibility>>, reading: Boolean, busy: Boolean, onMore: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val quick = quickOf(offered)
  val offline = offered.any { (it.second as? Eligibility.Disabled)?.reason == DisabledReason.Offline }
  Surface(
    Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp).widthIn(max = 480.dp).testTag("selection-bar"),
    RoundedCornerShape(34.dp), colors.surfaceContainerHigh, shadowElevation = 10.dp, border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .35f)),
  ) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
      if (offline) OfflineNote(Modifier.padding(start = 18.dp, end = 18.dp, top = 12.dp))
      Row(Modifier.heightIn(min = 66.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Count(selected.size, busy || reading) { actions.selection.clear() }
        Row(Modifier.padding(start = 8.dp).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
          for ((action, eligibility) in quick) {
            val face = faceOf(eligibility.verb ?: continue)
            Button(action, face.icon, tr(face.label), eligibility, busy, actions)
          }
          if (offered.size > quick.size) Plain(ActionIcons.More, tr(S.more), "action:more", enabled = true, why = null, onClick = onMore)
        }
      }
    }
  }
}

/** The first of the bar's group, in appendix B's order. */
private fun quickOf(offered: List<Pair<AssetAction, Eligibility>>) =
  offered.filter { (_, it) -> it.verb?.let(::faceOf)?.group == 0 }.take(ON_BAR)

@Composable
private fun Count(count: Int, working: Boolean, onClear: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  val haptics = LocalHaptics.current
  val selected = tr(S.selected_count, "count" to count)
  val close = tr(S.close)
  Row(
    Modifier.heightIn(min = 48.dp).clip(CircleShape).background(colors.primaryContainer).testTag("clear-selection")
      .combinedClickable(role = Role.Button, onClickLabel = close) {
        haptics.play(Haptic.Tick)
        onClear()
      }
      .semantics { contentDescription = selected }.padding(start = 12.dp, end = 16.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (working) CircularProgressIndicator(Modifier.size(20.dp).testTag("working"), colors.onPrimaryContainer, 2.dp)
    else Icon(Icons.Close, null, Modifier.size(20.dp), tint = colors.onPrimaryContainer)
    Text("$count", Modifier.padding(start = 7.dp), color = colors.onPrimaryContainer, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
  }
}

@Composable
private fun Button(action: AssetAction, icon: ImageVector, label: String, eligibility: Eligibility, busy: Boolean, actions: SelectionActions) {
  val why = (eligibility as? Eligibility.Disabled)?.reason?.let { reasonOf(it) }
  val enabled = eligibility is Eligibility.Enabled && !busy
  Plain(icon, label, "action:$action", enabled, why, onLong = if (action == AssetAction.Share) ({ actions.runChoosing(action) }) else null) { actions.run(action) }
}

@Composable
private fun reasonOf(reason: DisabledReason): String = when (reason) {
  DisabledReason.Offline -> tr(S.offline)
  DisabledReason.NothingOnServer -> tr(S.actions_reason_gone)
  DisabledReason.TurnedOff -> tr(S.actions_reason_unsupported)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Plain(icon: ImageVector, label: String, tag: String, enabled: Boolean, why: String?, onLong: (() -> Unit)? = null, onClick: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  val haptics = LocalHaptics.current
  val longLabel = if (onLong != null) tr(S.select_quality) else null
  Box(
    Modifier.size(width = 52.dp, height = 48.dp).testTag(tag).focusRing(source, CircleShape).pressed(source, Press.Control).clip(CircleShape)
      .combinedClickable(
        source, ripple(), enabled, role = Role.Button, onLongClickLabel = longLabel,
        onLongClick = onLong?.let { long -> { haptics.play(Haptic.LongPress); long() } }, onClick = onClick,
      )
      .semantics {
        contentDescription = label
        if (why != null) stateDescription = why
      }.alpha(if (enabled) 1f else .42f),
    Alignment.Center,
  ) { Icon(icon, null, Modifier.size(24.dp)) }
}

@Composable
private fun OfflineNote(modifier: Modifier = Modifier) {
  Row(modifier.testTag("offline-note"), verticalAlignment = Alignment.CenterVertically) {
    Icon(Icons.CloudOff, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(tr(S.backup_verify_offline), Modifier.padding(start = 7.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
  }
}

/** Every action with its name, in groups. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Sheet(actions: SelectionActions, selected: SelectionState, offered: List<Pair<AssetAction, Eligibility>>, busy: Boolean, onClose: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  // A sheet is a window of its own and does not inherit it.
  ModalBottomSheet(onClose, Modifier.semantics { testTagsAsResourceId = true }.testTag("action-sheet"), rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = colors.surfaceContainerLow) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
      Text(
        tr(S.selected_count, "count" to selected.size), Modifier.padding(start = 4.dp, bottom = 12.dp).semantics { heading() },
        style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
      )
      if (offered.any { (it.second as? Eligibility.Disabled)?.reason == DisabledReason.Offline }) OfflineNote(Modifier.padding(start = 4.dp, bottom = 14.dp))
      val groups = offered.groupBy { (_, it) -> it.verb?.let(::faceOf)?.group ?: 0 }.toSortedMap()
      for ((_, rows) in groups) {
        Column(Modifier.padding(bottom = 10.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(colors.surfaceContainerHigh)) {
          for ((action, eligibility) in rows) {
            val face = faceOf(eligibility.verb ?: continue)
            val why = (eligibility as? Eligibility.Disabled)?.reason?.let { reasonOf(it) }
            val enabled = eligibility is Eligibility.Enabled && !busy
            de.opennoodle.gallery.ui.design.components.ActionRow(
              face.icon, tr(face.label), "sheet:$action", Modifier.semantics { if (why != null) stateDescription = why }, sub = why, enabled = enabled,
              tint = if (face.icon == ActionIcons.DeleteForever || face.icon == ActionIcons.Trash) colors.error else androidx.compose.ui.graphics.Color.Unspecified,
            ) {
              onClose()
              actions.run(action)
            }
          }
        }
      }
    }
  }
}
