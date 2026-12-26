package de.opennoodle.gallery.ui.editing

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.opennoodle.gallery.core.rest.editor.Emoji
import de.opennoodle.gallery.core.rest.editor.EmojiGroup
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.Sheet
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Every emoji this device has a picture for, to stick on a photo or a collage. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StickerSheet(desk: MarkupDesk, onDismiss: () -> Unit, onOwn: (String) -> Unit, onPick: (String) -> Unit) = Sheet(tr(S.editor_markup_sticker), onDismiss) {
  val drawing = LocalDrawing.current
  val groups by produceState(emptyList<Pair<EmojiGroup, List<Emoji>>>()) {
    value = withContext(drawing) { Stickers.here }
  }
  val own = desk.own?.let { rememberOwnStickerSection(it, onOwn) }
  var query by remember { mutableStateOf("") }
  var tone by remember { mutableIntStateOf(desk.stickers.tone) }
  // They have the tone they were used with.
  val recent = remember { desk.stickers.recent.map { Emoji(it) } }

  Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
    OutlinedTextField(
      query, { query = it }, Modifier.weight(1f).testTag("sticker-search"), placeholder = { Text(tr(S.editor_sticker_search), maxLines = 1) }, leadingIcon = { Icon(Icons.Search, null) },
      trailingIcon = if (query.isEmpty()) null else { { RoundButton(Icons.Close, tr(S.clear), "sticker-search-clear") { query = "" } } },
      singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
    )
    Tones(tone) {
      tone = it
      desk.stickers = desk.stickers.copy(tone = it)
    }
  }
  if (query.isNotBlank()) {
    val found = remember(query, groups) { groups.flatMap { it.second }.filter { it.matches(query) } }
    if (found.isEmpty() && groups.isNotEmpty()) {
      Text(tr(S.no_results), Modifier.weight(1f).fillMaxWidth().testTag("sticker-none"), color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else {
      Grid { emoji(found, tone, "found", onPick) }
    }
  } else {
    Groups(own?.takeIf { it.isShown }, recent, groups, tone, onPick)
  }
}

@Composable
private fun ColumnScope.Groups(own: OwnStickerSection?, recent: List<Emoji>, groups: List<Pair<EmojiGroup, List<Emoji>>>, tone: Int, onPick: (String) -> Unit) {
  val scope = rememberCoroutineScope()
  val state = rememberLazyGridState()
  // Where each group's title is.
  val before = (own?.count ?: 0) + if (recent.isEmpty()) 0 else recent.size + 1
  val starts = remember(groups, before) { groups.runningFold(before) { at, group -> at + group.second.size + 1 } }
  val label = tr(S.editor_sticker_groups)
  Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).semantics { contentDescription = label }) {
    groups.forEachIndexed { i, (group, _) ->
      val name = tr(groupName(group))
      Box(
        Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clip(MaterialTheme.shapes.medium).testTag("sticker-group-${group.name}")
          .clickable(role = Role.Button) { scope.launch { state.scrollToItem(starts[i]) } }.semantics { contentDescription = name },
        Alignment.Center,
      ) { Text(groupPicture(group), style = MaterialTheme.typography.titleLarge) }
    }
  }
  Grid(state) {
    own?.apply { show() }
    if (recent.isNotEmpty()) {
      title("recent", S.recent)
      emoji(recent, tone, "recent", onPick)
    }
    for ((group, all) in groups) {
      title(group.name, groupName(group))
      emoji(all, tone, group.name, onPick)
    }
  }
}

@Composable
private fun ColumnScope.Grid(state: LazyGridState = rememberLazyGridState(), content: LazyGridScope.() -> Unit) {
  val cell = maxOf(48.dp, with(LocalDensity.current) { 44.sp.toDp() })
  LazyVerticalGrid(GridCells.Adaptive(cell), Modifier.weight(1f).fillMaxWidth().testTag("sticker-grid"), state, content = content)
}

private fun LazyGridScope.title(key: String, name: StringKey) = item("title-$key", { GridItemSpan(maxLineSpan) }, "title") {
  Text(tr(name), Modifier.padding(top = 12.dp, bottom = 4.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall)
}

private fun LazyGridScope.emoji(all: List<Emoji>, tone: Int, group: String, onPick: (String) -> Unit) = items(all, { "$group ${it.emoji}" }, contentType = { "emoji" }) { each ->
  val shown = each.with(tone)
  Box(
    Modifier.heightIn(min = 48.dp).clip(MaterialTheme.shapes.medium).testTag("sticker-$shown").clickable(role = Role.Button) { onPick(shown) },
    Alignment.Center,
    // The system reads an emoji out in the user's language.
  ) { Text(shown, style = MaterialTheme.typography.headlineMedium, maxLines = 1, softWrap = false) }
}

@Composable
private fun Tones(tone: Int, onPick: (Int) -> Unit) = Box {
  var isOpen by remember { mutableStateOf(false) }
  val hand = remember { Emoji("✋", hasTone = true) }
  val label = tr(S.editor_sticker_tone)
  Box(
    Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clip(MaterialTheme.shapes.medium).testTag("sticker-tone").clickable(role = Role.Button) { isOpen = true }
      .semantics { contentDescription = label },
    Alignment.Center,
  ) { Text(hand.with(tone), style = MaterialTheme.typography.titleLarge) }
  DropdownMenu(isOpen, { isOpen = false }) {
    for (each in Emoji.TONES.indices) {
      DropdownMenuItem(
        { Text(hand.with(each) + " " + tr(S.editor_sticker_tone_number, "number" to each + 1)) },
        {
          isOpen = false
          onPick(each)
        },
        Modifier.testTag("sticker-tone-$each"), leadingIcon = { RadioButton(each == tone, null) },
      )
    }
  }
}

private fun groupName(group: EmojiGroup): StringKey = when (group) {
  EmojiGroup.Smileys -> S.editor_sticker_smileys
  EmojiGroup.People -> S.editor_sticker_people
  EmojiGroup.Animals -> S.editor_sticker_animals
  EmojiGroup.Food -> S.editor_sticker_food
  EmojiGroup.Travel -> S.editor_sticker_travel
  EmojiGroup.Activities -> S.editor_sticker_activities
  EmojiGroup.Objects -> S.editor_sticker_objects
  EmojiGroup.Symbols -> S.editor_sticker_symbols
  EmojiGroup.Flags -> S.editor_sticker_flags
}

private fun groupPicture(group: EmojiGroup): String = when (group) {
  EmojiGroup.Smileys -> "😀"
  EmojiGroup.People -> "👋"
  EmojiGroup.Animals -> "🐶"
  EmojiGroup.Food -> "🍎"
  EmojiGroup.Travel -> "🚗"
  EmojiGroup.Activities -> "⚽"
  EmojiGroup.Objects -> "💡"
  EmojiGroup.Symbols -> "❤️"
  EmojiGroup.Flags -> "🏁"
}
