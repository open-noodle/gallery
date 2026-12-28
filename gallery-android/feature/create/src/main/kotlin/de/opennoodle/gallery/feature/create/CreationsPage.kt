package de.opennoodle.gallery.feature.create

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.create.Flipbook
import de.opennoodle.gallery.ui.design.components.EmptyState
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.LoadingSpinner
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.Notice
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.components.ToastHost
import de.opennoodle.gallery.ui.design.components.largePageBottom
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Every suggestion with why it is there, and what can be done with it. It opens at [focus], the card that was tapped. */
@Composable
fun CreationsPage(model: CreationsModel, focus: RemoteId?, open: (Route) -> Unit, onBack: () -> Unit) {
  val openRules = { open(Route.CreationRules) }
  val grid = rememberLazyGridState()
  val toasts = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()
  var isOpened by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(model) {
    // Not when it is seen again: from the rules, or in a window that turned.
    val isNew = !isOpened
    isOpened = true
    if (isNew) model.clearAnswered()
    val isFound = !isNew || grid.showItem(model, focus)
    model.load()
    // After the process ended nothing was here yet.
    if (!isFound) grid.showItem(model, focus)
  }
  fun say(text: suspend () -> String) {
    scope.launch {
      val said = text()
      // What is said now counts, not what was said before it.
      toasts.currentSnackbarData?.dismiss()
      toasts.showSnackbar(said)
    }
  }
  LargePage(
    tr(S.creations), onBack, Modifier.testTag("creations"),
    actions = { RoundButton(Icons.Tune, tr(S.creation_rules), "creation-rules", onClick = openRules) },
  ) {
    if (model.items.isNotEmpty()) Suggestions(model, grid, ::say, open) else Nothing(model, openRules)
    ToastHost(toasts, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
  }
}

/** True when there is nothing to look for, or it was found. */
private suspend fun LazyGridState.showItem(model: CreationsModel, focus: RemoteId?): Boolean {
  if (focus == null) return true
  val at = model.items.indexOfFirst { it.id == focus }
  // Above the first is the hint.
  if (at > 0) scrollToItem(at + 1)
  return at >= 0
}

@Composable
private fun Nothing(model: CreationsModel, openRules: () -> Unit) {
  val problem = model.problem
  if (!model.isLoaded && problem == null) return LoadingSpinner()
  EmptyState(CreateIcons.Wand, tr(S.creations), tr(problem ?: S.creations_empty), action = tr(S.creation_rules), actionTag = "creations-empty-rules", onAction = openRules)
}

@Composable
private fun Suggestions(model: CreationsModel, grid: LazyGridState, say: (suspend () -> String) -> Unit, open: (Route) -> Unit) =
  Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)), Alignment.TopCenter) {
    LazyVerticalGrid(
      GridCells.Adaptive(300.dp), Modifier.widthIn(max = 1100.dp).fillMaxSize().testTag("creations-list"), grid,
      PaddingValues(start = 18.dp, end = 18.dp, top = largePageTop(), bottom = largePageBottom()),
      verticalArrangement = Arrangement.spacedBy(32.dp), horizontalArrangement = Arrangement.spacedBy(28.dp),
    ) {
      item("hint", { GridItemSpan(maxLineSpan) }, "hint") {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
          Text(tr(S.creations_hint), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
          model.problem?.let { Problem(tr(it)) }
        }
      }
      items(model.items, { "${it.id}" }, contentType = { "creation" }) { CreationCard(model, it, say, open) }
    }
  }

@Composable
private fun CreationCard(model: CreationsModel, item: CreationsModel.Item, say: (suspend () -> String) -> Unit, open: (Route) -> Unit) {
  val words = LocalStrings.current
  val haptics = LocalHaptics.current
  val title = words.titleOf(item.creation.picture)
  LaunchedEffect(item.id) { model.draw(item.creation) }
  // What it became while it is seen, not what it was when it came into view.
  var felt by remember(item.id) { mutableStateOf(item.state) }
  LaunchedEffect(item.state) {
    val before = felt
    felt = item.state
    if (item.state == CreationsModel.State.Failed && before != item.state) haptics.play(Haptic.Reject)
    if (item.state is CreationsModel.State.Saved && before !is CreationsModel.State.Saved) haptics.play(Haptic.Confirm)
  }
  Column(Modifier.testTag("creation:${item.id}"), Arrangement.spacedBy(12.dp)) {
    CreationArt(model.images[item.id], title)
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
      Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
      Text(words.reasonOf(item.creation), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
    Answers(model, item, say, open)
  }
}

@Composable
private fun Answers(model: CreationsModel, item: CreationsModel.Item, say: (suspend () -> String) -> Unit, open: (Route) -> Unit) {
  val words = LocalStrings.current
  when (val state = item.state) {
    CreationsModel.State.Open, CreationsModel.State.Saving, CreationsModel.State.Failed -> {
      val isSaving = state == CreationsModel.State.Saving
      if (state == CreationsModel.State.Failed) Problem(tr(S.creation_save_failed), Modifier.testTag("creation-failed"))
      Choices {
        val film = model.film(item.creation)
        if (film != null) MainButton(tr(S.create_film), { open(film) }, Modifier.testTag("creation-film"), fill = false, small = true)
        else MainButton(tr(S.save), { model.save(item.id) }, Modifier.testTag("creation-save"), busy = isSaving, fill = false, small = true)
        SecondButton(tr(S.creation_not_for_me), { model.dismiss(item.id) }, Modifier.testTag("creation-dismiss"), enabled = !isSaving, fill = false, small = true)
      }
    }
    is CreationsModel.State.Saved -> {
      val photo = state.photo
      val said = if (photo == null) S.creation_waiting else if (state.isStacked) S.creation_saved_stacked else S.creation_saved
      Notice(tr(said), Modifier.testTag("creation-saved"), warning = false)
      if (photo != null) SecondButton(tr(S.collage_view), { open(Route.Asset(photo)) }, Modifier.testTag("creation-view"), fill = false, small = true)
    }
    CreationsModel.State.Filmed -> Notice(tr(S.film_making), Modifier.testTag("creation-filmed"), warning = false)
    CreationsModel.State.Dismissed -> {
      Text(tr(S.creation_not_for_me_question), style = MaterialTheme.typography.bodyMedium)
      Choices {
        SecondButton(
          tr(S.creation_turn_rule_off),
          {
            val name = item.creation.rule?.let(words::nameOf).orEmpty()
            // It is turned off also when the page is left at once.
            val turned = model.ports.scope.async { model.turnOff(item.id) }
            say { if (turned.await()) words.get(S.creation_rule_off, "name" to name) else words.get(S.errors_something_went_wrong) }
          },
          Modifier.testTag("creation-turn-off"), fill = false, small = true,
        )
        SecondButton(tr(S.creation_just_this), { model.remove(item.id) }, Modifier.testTag("creation-just-this"), fill = false, small = true)
      }
    }
  }
}

@Composable
private fun Choices(content: @Composable () -> Unit) =
  FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }

/** All of a creation: a collage that is cut off is no collage. A flipbook stands still for those who want less motion. */
@Composable
internal fun CreationArt(image: DrawnCreation?, label: String, modifier: Modifier = Modifier) {
  val shown by animateFloatAsState(if (image == null) 0f else 1f, LocalMotionPolicy.current.fade(), label = "creation")
  Box(
    modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceContainerHighest).clearAndSetSemantics {
      contentDescription = label
      role = Role.Image
    },
    Alignment.Center,
  ) {
    if (image != null) {
      val frames = remember(image) { image.frames.map { it.asImageBitmap() } }
      Image(
        frames[frameOf(frames.size)], null,
        Modifier.padding(16.dp).aspectRatio(image.first.width.toFloat() / image.first.height).alpha(shown).shadow(8.dp, MaterialTheme.shapes.extraSmall),
      )
    }
  }
}

/** Which of [count] pictures is shown now. */
@Composable
private fun frameOf(count: Int): Int {
  if (count == 1 || LocalMotionPolicy.current.reduced) return 0
  val order = remember(count) { Flipbook.order(count) }
  var at by remember(count) { mutableIntStateOf(0) }
  LaunchedEffect(order) {
    while (true) {
      delay(Flipbook.DELAY * 10L)
      at = (at + 1) % order.size
    }
  }
  return order[at]
}
