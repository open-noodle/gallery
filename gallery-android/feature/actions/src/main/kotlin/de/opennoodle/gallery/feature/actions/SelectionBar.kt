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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.AssetAction
import de.opennoodle.gallery.core.api.ActionVerb
import de.opennoodle.gallery.core.api.DisabledReason
import de.opennoodle.gallery.core.api.Eligibility
import de.opennoodle.gallery.core.api.SelectionState
import androidx.compose.material3.HorizontalDivider
import de.opennoodle.gallery.ui.design.components.ActionRow
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.Notice
import de.opennoodle.gallery.ui.design.components.Sheet
import de.opennoodle.gallery.ui.design.components.ToastHost
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.shell.LocalTabRoot
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.shell.LocalSelectionSearch
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring

/** At most this many on the bar; the rest, and all of them with their names, in the sheet. */
private const val ON_BAR = 4

/** A selection's action as other surfaces offer it (search's typing, 21i): what the bar runs, its name, symbol and whether it removes. */
class OfferedAction(val action: AssetAction, val label: StringKey, val icon: ImageVector, val removes: Boolean, val offline: Boolean)

/** What the bar and its sheet offer now, in their order: enabled ones, and those only offline keeps from running. */
fun SelectionActions.offeredNow(): List<OfferedAction> = offered.value.orEmpty().mapNotNull { (action, eligibility) ->
  val verb = eligibility.verb ?: return@mapNotNull null
  val offline = (eligibility as? Eligibility.Disabled)?.reason == DisabledReason.Offline
  if (eligibility !is Eligibility.Enabled && !offline) return@mapNotNull null
  val face = faceOf(verb)
  OfferedAction(action, face.label, face.icon, verb in removing, offline)
}

/**
 * Everything of a selection's actions on a page: the bar in place of the dock, its sheet, its questions and what is said afterwards. A
 * page puts it into a box over its photos. [bottom]: what the dock covers when it comes back, so that messages stay above it. [messages]
 * may be shared with what other slices say.
 */
@Composable
fun BoxScope.SelectionActionsLayer(
  actions: SelectionActions, bottom: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier,
  messages: androidx.compose.material3.SnackbarHostState = remember { androidx.compose.material3.SnackbarHostState() },
  /** False while the page is searched: the search's chrome draws the bar above its field (search spec 4.5). */
  showBar: Boolean = true,
) {
  val selected by actions.selection.state.collectAsStateWithLifecycle()
  ActionMessages(actions, messages)
  if (showBar) SelectionBar(actions, Modifier.align(Alignment.BottomCenter).then(modifier))
  ActionQuestions(actions)
  ToastHost(
    messages,
    Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
      .padding(bottom = if (!showBar) SEARCHED_HEIGHT else if (selected.isEmpty) bottom else BAR_HEIGHT).testTag("action-messages"),
  )
}

/** The search's field and the bar above it (search spec 10.4). */
private val SEARCHED_HEIGHT = 166.dp

private val BAR_HEIGHT = 96.dp

/**
 * Slides in while something is selected. Holds what it showed while it leaves. [inline]: standing in the search's chrome above its
 * field, which keeps the system bar's room (search spec 4.5).
 */
@Composable
fun SelectionBar(actions: SelectionActions, modifier: Modifier = Modifier, inline: Boolean = false) {
  val selected by actions.selection.state.collectAsStateWithLifecycle()
  val offered by actions.offered.collectAsStateWithLifecycle()
  val busy by actions.busy.collectAsStateWithLifecycle()
  val policy = LocalMotionPolicy.current
  var sheet by rememberSaveable { mutableStateOf(false) }
  val kept = remember { arrayOf<Pair<SelectionState, List<Pair<AssetAction, Eligibility>>>?>(null) }
  if (!selected.isEmpty) kept[0] = selected to (offered ?: kept[0]?.second.orEmpty())
  // A page that is a tab of the bar (spec 6): the dock gives way to this bar, as it does to the Library's.
  LocalTabRoot.current?.let { root ->
    val selecting = !selected.isEmpty
    DisposableEffect(root, selecting) {
      root.selecting = selecting
      onDispose { root.selecting = false }
    }
  }
  AnimatedVisibility(
    !selected.isEmpty, modifier,
    enter = slideInVertically(policy.movement(Spring.ChromeIn)) { it } + fadeIn(policy.fade()),
    exit = slideOutVertically(policy.movement(Spring.ChromeOut)) { it } + fadeOut(policy.fade()),
  ) {
    val (state, shown) = kept[0] ?: return@AnimatedVisibility
    Bar(actions, state, shown, offered == null, busy, inline) { sheet = true }
  }
  if (sheet && !selected.isEmpty) ActionSheet(actions, selected, offered.orEmpty(), busy) { sheet = false }
  else if (sheet) sheet = false
}

@Composable
private fun Bar(
  actions: SelectionActions, selected: SelectionState, offered: List<Pair<AssetAction, Eligibility>>, reading: Boolean, busy: Boolean, inline: Boolean,
  onMore: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val quick = quickOf(offered)
  val offline = offered.any { (it.second as? Eligibility.Disabled)?.reason == DisabledReason.Offline }
  val search = LocalSelectionSearch.current
  Surface(
    (if (inline) Modifier.padding(horizontal = 16.dp, vertical = 4.dp) else Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp))
      .widthIn(max = 480.dp).testTag("selection-bar"),
    MaterialTheme.shapes.large, colors.surfaceContainerHigh, shadowElevation = 10.dp, border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .35f)),
  ) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
      if (offline) OfflineNote(Modifier.padding(start = 18.dp, end = 18.dp, top = 12.dp))
      Row(Modifier.heightIn(min = 66.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Count(selected.size, busy || reading) { actions.selection.clear() }
        Row(Modifier.padding(start = 8.dp).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
          // Search with the selection (4.5): typing opens with these photos' actions first. It stands after what everybody may do.
          val searchBefore = quick.firstOrNull { it.first !in FOR_EVERYBODY }?.first
          for ((action, eligibility) in quick) {
            val face = faceOf(eligibility.verb ?: continue)
            if (search != null && action == searchBefore) SearchButton(search)
            BarButton(action, face.icon, tr(face.label), eligibility, busy, actions)
          }
          if (search != null && searchBefore == null) SearchButton(search)
          if (offered.size > quick.size) Plain(ActionIcons.More, tr(S.more), "action:more", enabled = true, why = null, onClick = onMore)
        }
      }
    }
  }
}

@Composable
private fun SearchButton(search: () -> Unit) = Plain(Icons.Search, tr(S.search), "selection-search", enabled = true, why = null, onClick = search)

/** What any photo takes, whoever owns it: first on the bar, in this order, so that their places do not move with the selection. */
private val FOR_EVERYBODY = listOf(AssetAction.Share, AssetAction.AddTo)

/** Then what only some take, the one that removes last. */
private val BAR_ORDER = FOR_EVERYBODY + listOf(AssetAction.Favorite, AssetAction.Restore, AssetAction.Lock, AssetAction.Delete)

/**
 * The first of the bar's group, in [BAR_ORDER]: Share and Add to keep their places whoever owns what is selected, and what only an
 * owner may do follows them (owner, 2026-12-06). The sheet keeps appendix B's order.
 */
private fun quickOf(offered: List<Pair<AssetAction, Eligibility>>) = offered.filter { (_, it) -> it.verb?.let(::faceOf)?.group == 0 }
  .sortedBy { (action, _) -> BAR_ORDER.indexOf(action).let { if (it < 0) BAR_ORDER.size else it } }.take(ON_BAR)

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
private fun BarButton(action: AssetAction, icon: ImageVector, label: String, eligibility: Eligibility, busy: Boolean, actions: SelectionActions) {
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
private fun ActionSheet(actions: SelectionActions, selected: SelectionState, offered: List<Pair<AssetAction, Eligibility>>, busy: Boolean, onClose: () -> Unit) {
  Sheet(tr(S.selected_count, "count" to selected.size), onClose, Modifier.testTag("action-sheet"), rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
      if (offered.any { (it.second as? Eligibility.Disabled)?.reason == DisabledReason.Offline }) {
        Notice(tr(S.backup_verify_offline), Modifier.testTag("sheet-offline-note"), warning = false)
      }
      val groups = offered.groupBy { (_, it) -> it.verb?.let(::faceOf)?.group ?: 0 }.toSortedMap()
      for ((_, rows) in groups) {
        // What removes comes last in its group, after a divider, in red.
        val ordered = rows.filter { (_, it) -> it.verb != null }.sortedBy { (_, it) -> it.verb in removing }
        Group {
          ordered.forEachIndexed { i, (action, eligibility) ->
            val verb = eligibility.verb ?: return@forEachIndexed
            val face = faceOf(verb)
            val why = (eligibility as? Eligibility.Disabled)?.reason?.let { reasonOf(it) }
            val enabled = eligibility is Eligibility.Enabled && !busy
            val danger = verb in removing
            if (danger && i > 0 && ordered[i - 1].second.verb !in removing) HorizontalDivider()
            ActionRow(face.icon, tr(face.label), "sheet:$action", Modifier.semantics { if (why != null) stateDescription = why }, sub = why, enabled = enabled, danger = danger) {
              onClose()
              actions.run(action)
            }
          }
        }
      }
    }
  }
}

/** What takes photos away from somewhere: red (spec "Colour"). */
private val removing = setOf(
  ActionVerb.Trash, ActionVerb.DeleteForever, ActionVerb.DeleteFromDevice, ActionVerb.RemoveFromSpaces, ActionVerb.RemoveFromSpace, ActionVerb.RemoveFromAlbum,
  ActionVerb.RemoveDeviceCopy,
)
