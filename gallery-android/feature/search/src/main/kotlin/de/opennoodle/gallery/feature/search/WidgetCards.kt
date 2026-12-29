package de.opennoodle.gallery.feature.search

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.rest.search.DateFilter
import de.opennoodle.gallery.core.rest.search.Options
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.SearchWidget
import de.opennoodle.gallery.core.rest.search.SearchWidgetState
import de.opennoodle.gallery.core.rest.search.WidgetEntry
import de.opennoodle.gallery.core.rest.search.WidgetOption
import de.opennoodle.gallery.core.rest.search.WidgetSize
import de.opennoodle.gallery.core.rest.search.WordsIn
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Skeleton
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics

// What a widget of the Filters page shows at each size, as the iOS build draws it
// (`WidgetViews.swift`): the generic contents every widget gets, and the custom ones of People, When, Places, Rating's Row and
// Text's Row. Values inside a widget apply at once; a tap anywhere else on it opens its picker, or flips a toggle.

/** What a widget's contents draw from: the open search, the widget at its size, and its colours (`onPrimary` while it is on). */
@Stable
internal class WidgetContext(
  val model: SearchModel,
  val widget: SearchWidget,
  val size: WidgetSize,
  val isActive: Boolean,
  val state: SearchState,
  val options: Options,
  val words: Words,
  /** The ink of the contents, and of what is secondary in them. */
  val ink: Color,
  val soft: Color,
  /** A tap off the values: the picker, or a toggle's flip. */
  val open: () -> Unit,
  val pick: (WidgetOption) -> Unit,
) {
  val filters get() = state.filters
  val all: List<WidgetOption>? get() = widget.options(options)
  val chosen: Set<String> get() = widget.selected(filters)

  fun isEmpty(option: WidgetOption) = isEmptyChoice(option.count, option.id in chosen)

  /** The name, short where the widget is one row and narrow. */
  val name: String get() = words.key(if (size.columns <= 2 && size.rows == 1) widget.shortName else widget.name)

  fun label(option: WidgetOption) = words.text(option.label)

  fun tag(option: WidgetOption) = "value-${widget.id.wire}-${label(option)}"
}

/**
 * One widget: a `surfaceContainer` card with 16 dp corners, filled with `primary` while its filter is on, its contents then in
 * `onPrimary`; at 0.38 where the other filters leave it nothing (#910). Exactly its cells, whatever its contents would like.
 * [isEditing]: inert, as edit mode wants it.
 */
@Composable
internal fun WidgetCard(
  model: SearchModel, entry: WidgetEntry, shown: SearchWidgetState, state: SearchState, options: Options, words: Words, isEditing: Boolean,
  onOpen: () -> Unit, modifier: Modifier = Modifier,
  /** In edit mode, what TalkBack has of it: its size, the moves and Hide. */
  editing: EditWords? = null,
) {
  val colors = MaterialTheme.colorScheme
  val haptics = LocalHaptics.current
  val widget = shown.descriptor
  val on = shown.isActive
  val ink = if (on) colors.onPrimary else colors.onSurface
  val soft = if (on) colors.onPrimary.copy(alpha = .85f) else colors.onSurfaceVariant
  val open by rememberUpdatedState(onOpen)
  val c = WidgetContext(
    model, widget, entry.size, on, state, options, words, ink, soft,
    open = {
      if (shown.isEnabled && !isEditing) {
        haptics.play(Haptic.Tick)
        if (widget.kind == SearchWidget.Kind.Toggle) model.flip(widget.id) else open()
      }
    },
    pick = { option ->
      haptics.play(if (option.id in widget.selected(state.filters)) Haptic.ToggleOff else Haptic.ToggleOn)
      model.select(widget.id, option)
    },
  )
  val name = c.name
  val value = words.values(widget.accessibilityValue(state.filters))
  Box(
    modifier.clip(MaterialTheme.shapes.medium).background(if (on) colors.primary else colors.surfaceContainer)
      .alpha(if (shown.isEnabled) 1f else GREYED)
      .clickable(enabled = shown.isEnabled && !isEditing, role = Role.Button, onClickLabel = name, onClick = c.open)
      .semantics {
        contentDescription = name
        stateDescription = editing?.size ?: value
        selected = on
        if (editing != null) customActions = editing.actions
      }
      .testTag("widget-${widget.id.wire}"),
  ) {
    CompositionLocalProvider(LocalContentColor provides ink) {
      val padding = if (entry.size == WidgetSize.Tile) Modifier.padding(6.dp) else Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
      Box(padding.fillMaxSize()) { WidgetContent(c) }
    }
  }
}

/** The contents of the widgets that draw their own at a size (the descriptor's `customSizes`); every other size the generic ones. */
@Composable
private fun WidgetContent(c: WidgetContext) {
  if (c.widget.isCustom(c.size)) {
    when (c.widget.id) {
      de.opennoodle.gallery.core.rest.search.SearchWidgetId.People -> return PeopleContent(c)
      de.opennoodle.gallery.core.rest.search.SearchWidgetId.When -> return WhenContent(c)
      de.opennoodle.gallery.core.rest.search.SearchWidgetId.Places -> return PlacesContent(c)
      de.opennoodle.gallery.core.rest.search.SearchWidgetId.Rating -> return RatingContent(c)
      de.opennoodle.gallery.core.rest.search.SearchWidgetId.Text -> return TextContent(c)
      else -> Unit
    }
  }
  GenericContent(c)
}

// ---- Parts

/** The symbol, the name, and what it is set to at the end (18 dp icon, name 500 14/18, value 12/16). */
@Composable
private fun Header(c: WidgetContext, value: String? = null, end: (@Composable () -> Unit)? = null) {
  Row(Modifier.fillMaxWidth().heightIn(min = 18.dp).clearAndSetSemantics { }, Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
    Icon(c.widget.symbol(c.filters).icon(), null, Modifier.size(18.dp), tint = c.soft)
    // The name first; what it is set to takes what is left at the end.
    Text(c.name, style = NAME, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (value != null) {
      Text(value, Modifier.weight(1f), color = c.soft, style = VALUE, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End)
    } else {
      Spacer(Modifier.weight(1f))
    }
    end?.invoke()
  }
}

private val NAME @Composable get() = MaterialTheme.typography.labelLarge
private val VALUE @Composable get() = MaterialTheme.typography.bodySmall

/**
 * A value as the viewer's tag chip: 1 dp `outlineVariant`, 8 dp corners, 12/16, 2 × 8 padding. Chosen,
 * `secondaryContainer`; on an active widget the chosen one is `onPrimary` with `primary` words.
 */
@Composable
private fun ValueChip(c: WidgetContext, option: WidgetOption, modifier: Modifier = Modifier, label: String = c.label(option)) {
  val colors = MaterialTheme.colorScheme
  val chosen = option.id in c.chosen
  val empty = c.isEmpty(option)
  val fill = when {
    chosen && c.isActive -> colors.onPrimary
    chosen -> colors.secondaryContainer
    else -> Color.Transparent
  }
  val words = when {
    chosen && c.isActive -> colors.primary
    chosen -> colors.onSecondaryContainer
    else -> c.ink
  }
  val edge = when {
    chosen -> Color.Transparent
    c.isActive -> colors.onPrimary.copy(alpha = .45f)
    else -> colors.outlineVariant
  }
  Text(
    label,
    modifier.clip(MaterialTheme.shapes.small).background(fill).border(1.dp, edge, MaterialTheme.shapes.small)
      .selectable(chosen, !empty, Role.Checkbox) { c.pick(option) }.alpha(if (empty) GREYED else 1f)
      .padding(horizontal = 8.dp, vertical = 2.dp).testTag(c.tag(option)),
    color = words, style = VALUE, maxLines = 1, textAlign = TextAlign.Center,
  )
}

/** A value as a line: its name, its count at the end (10.4 `.lr`: 14/20); bold when chosen. */
@Composable
private fun ValueLine(c: WidgetContext, option: WidgetOption, indent: Boolean = false) {
  val chosen = option.id in c.chosen
  val empty = c.isEmpty(option)
  Row(
    Modifier.fillMaxWidth().heightIn(min = 20.dp).selectable(chosen, !empty, Role.Checkbox) { c.pick(option) }.alpha(if (empty) GREYED else 1f)
      .padding(start = if (indent) 12.dp else 0.dp, top = 1.dp, bottom = 1.dp).testTag(c.tag(option)),
    Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
  ) {
    Text(
      c.label(option), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = if (chosen) FontWeight.Bold else FontWeight.Normal,
      maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
    Text(c.words.number(option.count), color = c.soft, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), maxLines = 1)
  }
}

/** Lines still on their way: the shared skeleton, never a spinner. */
@Composable
private fun SkeletonLines(count: Int) {
  Column(Modifier.testTag("skeleton"), Arrangement.spacedBy(6.dp)) {
    repeat(count) { n -> Skeleton(Modifier.size((60 + (n * 37) % 70).dp, 12.dp)) }
  }
}

/** As many whole children as fit on one line; never one cut short. */
@Composable
private fun Fitting(spacing: Dp, content: @Composable () -> Unit) {
  Layout(content, Modifier.fillMaxWidth()) { measurables, constraints ->
    val gap = spacing.roundToPx()
    val placeables = measurables.map { it.measure(constraints.copy(minWidth = 0)) }
    var x = 0
    val shown = placeables.takeWhile { p ->
      val fits = x + p.width <= constraints.maxWidth || x == 0
      if (fits) x += p.width + gap
      fits
    }
    val height = shown.maxOfOrNull { it.height } ?: 0
    layout(constraints.maxWidth, height) {
      var at = 0
      for (p in shown) {
        p.place(at, (height - p.height) / 2)
        at += p.width + gap
      }
    }
  }
}

// ---- Generic contents, by size

@Composable
private fun GenericContent(c: WidgetContext) {
  when (c.size) {
    WidgetSize.Tile -> Tile(c)
    WidgetSize.Strip -> Strip(c)
    WidgetSize.Row -> RowContent(c)
    else -> ListContent(c)
  }
}

/** The symbol and the short name, or the first value and "+N" (icon 24, label 500 12/16). */
@Composable
private fun Tile(c: WidgetContext) {
  // A fixed choice in the words it is offered in.
  val fixed = if (c.widget.optionsFrom == SearchWidget.OptionsFrom.Fixed) c.all?.filter { it.id in c.chosen }?.map { it.label }?.ifEmpty { null } else null
  val short = WidgetValues.short(fixed ?: c.widget.tokens(c.filters).map { it.text }, c.widget.kind == SearchWidget.Kind.Toggle, c.words::text, c.words.key(c.widget.shortName))
  val name = if (c.isActive) short else c.words.key(c.widget.shortName)
  val style = MaterialTheme.typography.labelMedium
  val measurer = rememberTextMeasurer()
  BoxWithConstraints(Modifier.fillMaxSize().clearAndSetSemantics { }) {
    // A toggle's name of several words goes on two lines when one is too short, under a smaller symbol.
    val wide = c.widget.kind == SearchWidget.Kind.Toggle && ' ' in name &&
      measurer.measure(name, style, maxLines = 1).size.width > constraints.maxWidth
    Column(Modifier.fillMaxSize(), Arrangement.spacedBy(if (wide) 0.dp else 2.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
      Icon(c.widget.symbol(c.filters).icon(), null, Modifier.size(if (wide) 18.dp else 24.dp), tint = if (c.isActive) c.ink else c.soft)
      Text(name, style = style, maxLines = if (wide) 2 else 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
  }
}

/** A toggle's switch; a list's first values as chips; Text's value. */
@Composable
private fun Strip(c: WidgetContext) {
  when {
    c.widget.kind == SearchWidget.Kind.Toggle -> Toggle(c)
    c.widget.optionsFrom == SearchWidget.OptionsFrom.None -> Column(Modifier.fillMaxSize(), Arrangement.spacedBy(4.dp)) {
      Header(c)
      Text(c.words.values(c.widget.accessibilityValue(c.filters)), color = c.soft, style = VALUE, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    else -> Column(Modifier.fillMaxSize(), Arrangement.spacedBy(4.dp)) {
      Header(c)
      val shown = WidgetValues.first(c.all, c.chosen, WidgetValues.shown(WidgetSize.Strip))
      if (shown == null) Skeleton(Modifier.size(90.dp, 18.dp)) else Fitting(4.dp) { shown.forEach { ValueChip(c, it) } }
    }
  }
}

@Composable
private fun Toggle(c: WidgetContext) {
  Column(Modifier.fillMaxSize(), Arrangement.spacedBy(4.dp, if (c.size == WidgetSize.Row) Alignment.CenterVertically else Alignment.Top)) {
    Header(c, end = { MiniSwitch(c) })
    c.all?.firstOrNull()?.count?.let { Text(tr(S.memory_assets_count, "count" to it), color = c.soft, style = VALUE) }
  }
}

/** A switch the size of the mockup's (36 × 20): `onPrimary` with a `primary` knob on an active widget. */
@Composable
private fun MiniSwitch(c: WidgetContext) {
  val colors = MaterialTheme.colorScheme
  val on = c.isActive
  Box(
    Modifier.size(36.dp, 20.dp).clip(CircleShape).background(if (on) colors.onPrimary else colors.surfaceContainerHighest)
      .border(2.dp, if (on) colors.onPrimary else colors.outline, CircleShape)
      .toggleable(on, role = Role.Switch) { c.open() }.testTag("switch-${c.widget.id.wire}"),
    if (on) Alignment.CenterEnd else Alignment.CenterStart,
  ) {
    Box(Modifier.padding(horizontal = if (on) 1.dp else 3.dp).size(if (on) 14.dp else 10.dp).clip(CircleShape).background(if (on) colors.primary else colors.outline))
  }
}

/** Segments with "All" first where there are three choices or fewer; scrolling chips otherwise. */
@Composable
private fun RowContent(c: WidgetContext) {
  if (c.widget.kind == SearchWidget.Kind.Toggle) return Toggle(c)
  val all = c.all
  Column(Modifier.fillMaxSize(), Arrangement.spacedBy(4.dp)) {
    Header(c)
    when {
      all == null -> Skeleton(Modifier.size(160.dp, 18.dp))
      WidgetValues.isSegments(c.widget, all) -> Segments(c, all)
      else -> {
        val shown = WidgetValues.first(all, c.chosen, WidgetValues.shown(WidgetSize.Row)).orEmpty()
        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(4.dp)) { shown.forEach { ValueChip(c, it) } }
      }
    }
  }
}

/** All, then each option (10.4 `.segw`: 24 high, 12/16); the chosen filled. */
@Composable
private fun Segments(c: WidgetContext, all: List<WidgetOption>) {
  val colors = MaterialTheme.colorScheme
  val chosen = c.chosen
  val edge = if (c.isActive) colors.onPrimary.copy(alpha = .45f) else colors.outline
  Row(Modifier.fillMaxWidth().height(24.dp).clip(CircleShape).border(1.dp, edge, CircleShape).testTag("segments-${c.widget.id.wire}")) {
    val choices = listOf<WidgetOption?>(null) + all
    choices.forEachIndexed { i, option ->
      val on = if (option == null) chosen.isEmpty() else option.id in chosen
      val fill = when {
        !on -> Color.Transparent
        c.isActive -> colors.onPrimary
        else -> colors.secondaryContainer
      }
      val ink = when {
        on && c.isActive -> colors.primary
        on -> colors.onSecondaryContainer
        else -> c.ink
      }
      if (i > 0) Spacer(Modifier.width(1.dp).fillMaxHeight().background(edge))
      Box(
        Modifier.weight(1f).fillMaxHeight().background(fill)
          .selectable(on, role = Role.RadioButton) { if (option == null) c.model.clear(c.widget.id) else if (!on) c.pick(option) }
          .testTag(if (option == null) "value-${c.widget.id.wire}-all" else c.tag(option)),
        Alignment.Center,
      ) { Text(if (option == null) c.words.all else c.label(option), color = ink, style = VALUE, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
  }
}

/** Small four values in one column, Medium six in two, Large twelve in two and "View all". */
@Composable
private fun ListContent(c: WidgetContext) {
  val n = WidgetValues.shown(c.size)
  Column(Modifier.fillMaxSize(), Arrangement.spacedBy(4.dp)) {
    Header(c)
    val shown = WidgetValues.first(c.all, c.chosen, n)
    if (shown == null) {
      SkeletonLines(minOf(n, 4))
    } else {
      Columns(WidgetValues.columns(c.size), shown) { ValueLine(c, it) }
      if (c.size == WidgetSize.Large && WidgetValues.hasMore(c.all, n)) ViewAll(c)
    }
  }
}

/** [items] in [count] columns, row by row, as iOS's grid fills them. */
@Composable
private fun <T> Columns(count: Int, items: List<T>, spacing: Dp = 14.dp, cell: @Composable (T) -> Unit) {
  Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(0.dp)) {
    for (line in items.chunked(count)) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(spacing)) {
      for (item in line) Box(Modifier.weight(1f)) { cell(item) }
      repeat(count - line.size) { Spacer(Modifier.weight(1f)) }
    }
  }
}

@Composable
private fun ViewAll(c: WidgetContext) {
  Text(
    tr(S.view_all), Modifier.clickable(role = Role.Button, onClick = c.open).padding(vertical = 2.dp).testTag("widget-${c.widget.id.wire}-all"),
    color = if (c.isActive) c.ink else MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge,
  )
}

// ---- People

/** Faces: Small four without names, Medium a row of five with names, Large twelve in four columns. The chosen first, ringed. */
@Composable
private fun PeopleContent(c: WidgetContext) {
  val chosen = c.filters.people
  val n = WidgetValues.faces(c.size)
  val side = when (c.size) {
    WidgetSize.Small -> 40.dp
    WidgetSize.Medium -> 44.dp
    else -> 48.dp
  }
  Column(Modifier.fillMaxSize(), Arrangement.spacedBy(6.dp)) {
    Header(c, value = if (c.size != WidgetSize.Small && chosen.isNotEmpty()) tr(S.selected_count, "count" to chosen.size) else null)
    val people = WidgetValues.people(c.all, chosen, n)
    Box(Modifier.fillMaxWidth().weight(1f), Alignment.Center) {
      val columns = WidgetValues.faceColumns(c.size)
      if (people == null) {
        Columns(columns, List(n) { it }, 4.dp) { Box(Modifier.fillMaxWidth().padding(vertical = 3.dp), Alignment.Center) { Skeleton(Modifier.size(side), CircleShape) } }
      } else {
        Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(if (c.size == WidgetSize.Large) 12.dp else 6.dp)) {
          for (line in people.chunked(columns)) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
            for (person in line) Box(Modifier.weight(1f), Alignment.Center) { FaceValue(c, person, side) }
            repeat(columns - line.size) { Spacer(Modifier.weight(1f)) }
          }
        }
      }
    }
  }
}

/** A face: a 2 dp `primary` ring and a ring of `onPrimary` around it when chosen (mockup `.pp`); its name from Medium up. */
@Composable
private fun FaceValue(c: WidgetContext, option: WidgetOption, side: Dp) {
  val colors = MaterialTheme.colorScheme
  val chosen = option.id in c.chosen
  val name = c.words.person(c.label(option))
  Column(
    Modifier.selectable(chosen, !c.isEmpty(option), Role.Checkbox) { c.pick(option) }.alpha(if (c.isEmpty(option)) GREYED else 1f)
      .semantics(mergeDescendants = true) { contentDescription = name; stateDescription = c.words.number(option.count) }
      .testTag("value-people-${c.label(option)}"),
    Arrangement.spacedBy(2.dp), Alignment.CenterHorizontally,
  ) {
    val ring = if (chosen) Modifier.border(2.dp, if (c.isActive) colors.onPrimary else colors.primary, CircleShape).padding(3.dp) else Modifier
    FaceOf(option.face, side, ring, c.label(option), option.symbol == de.opennoodle.gallery.core.rest.search.SearchSymbol.Pets)
    if (c.size != WidgetSize.Small) Text(name, style = VALUE, maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}

// ---- When

/** Years as bars, oldest at the start, each tapped for its year; Large adds the months of the chosen or latest year. */
@Composable
private fun WhenContent(c: WidgetContext) {
  val colors = MaterialTheme.colorScheme
  val date = c.filters.date
  val months = c.options.months
  Column(Modifier.fillMaxSize(), Arrangement.spacedBy(4.dp)) {
    Header(c, value = date?.let(c.words::date) ?: if (c.size == WidgetSize.Small) null else tr(S.filter_sheet_deep_when_any_year))
    if (months == null) {
      Skeleton(Modifier.fillMaxWidth().weight(1f))
      return@Column
    }
    val years = WidgetValues.years(months, c.size)
    val most = maxOf(1, years.maxOfOrNull { it.count } ?: 1)
    val shownYear = yearOf(date) ?: years.lastOrNull()?.year
    Row(Modifier.fillMaxWidth().then(if (c.size == WidgetSize.Large) Modifier.height(96.dp) else Modifier.weight(1f)), Arrangement.spacedBy(4.dp), Alignment.Bottom) {
      for (year in years) {
        val on = yearOf(date) == year.year
        val bar = when {
          on && c.isActive -> colors.onPrimary
          on -> colors.primary
          c.isActive -> colors.onPrimary.copy(alpha = .4f)
          else -> colors.onSurface.copy(alpha = .2f)
        }
        Box(
          Modifier.weight(1f).fillMaxHeight().selectable(on, role = Role.Checkbox) { setDate(c, DateFilter.Year(year.year)) }
            .semantics { contentDescription = "${year.year}"; stateDescription = c.words.number(year.count) }.testTag("value-when-${year.year}"),
          Alignment.BottomCenter,
        ) {
          Box(Modifier.fillMaxWidth().fillMaxHeight((year.count.toFloat() / most).coerceIn(.06f, 1f)).clip(MaterialTheme.shapes.extraSmall).background(bar))
        }
      }
    }
    if (years.isNotEmpty()) Row(Modifier.fillMaxWidth().alpha(.7f).clearAndSetSemantics { }) {
      Text("${years.first().year}", style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"))
      Spacer(Modifier.weight(1f))
      Text("${years.last().year}", style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"))
    }
    if (c.size == WidgetSize.Large && shownYear != null) MonthCells(c, shownYear, date)
  }
}

private fun yearOf(date: DateFilter?): Int? = when (date) {
  is DateFilter.Year -> date.year
  is DateFilter.Month -> date.year
  else -> null
}

private fun setDate(c: WidgetContext, tapped: DateFilter) {
  c.pick(WidgetOption(if (tapped is DateFilter.Month) "${tapped.year}-${tapped.month}" else "${(tapped as DateFilter.Year).year}", de.opennoodle.gallery.core.rest.search.WidgetText.Date(tapped)))
}

/** The months of [year], six to a line, as value chips; those without photos greyed. */
@Composable
private fun MonthCells(c: WidgetContext, year: Int, date: DateFilter?) {
  val counts = WhenChoices(c.options.months).years.firstOrNull { it.year == year }?.counts.orEmpty()
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text("$year", style = MaterialTheme.typography.titleSmall)
    Columns(6, (1..12).toList(), 4.dp) { month ->
      val option = WidgetOption("$year-$month", de.opennoodle.gallery.core.rest.search.WidgetText.Date(DateFilter.Month(year, month)), counts[month] ?: 0)
      ValueChip(c, option, Modifier.fillMaxWidth(), c.words.monthName(month))
    }
  }
}

// ---- Places

/** Small three countries, Medium six places by count in two columns, Large nine with their cities and "View all". */
@Composable
private fun PlacesContent(c: WidgetContext) {
  Column(Modifier.fillMaxSize(), Arrangement.spacedBy(4.dp)) {
    Header(c, value = if (c.size == WidgetSize.Small) null else c.filters.place?.let { it.city ?: it.country })
    val all = c.all
    if (all == null) {
      SkeletonLines(3)
      return@Column
    }
    val shown = WidgetValues.places(all, c.size)
    when (c.size) {
      WidgetSize.Medium -> Columns(2, shown) { ValueLine(c, it) }
      else -> shown.forEach { ValueLine(c, it, indent = it.parent != null && c.size == WidgetSize.Large) }
    }
    if (c.size == WidgetSize.Large && all.size > shown.size) ViewAll(c)
  }
}

// ---- Rating

/** Five stars: at least that many; the chosen minimum again clears it. TalkBack adjusts it, as a slider. */
@Composable
private fun RatingContent(c: WidgetContext) {
  val colors = MaterialTheme.colorScheme
  val haptics = LocalHaptics.current
  val stars = c.filters.minRating
  fun set(next: Int?) {
    haptics.play(if (next == null) Haptic.ToggleOff else Haptic.ToggleOn)
    c.model.update { it.minRating(next) }
  }
  val any = tr(S.filter_sheet_deep_rating_any)
  val value = stars?.let { tr(S.filter_chip_rating, "rating" to it) } ?: any
  Column(Modifier.fillMaxSize(), Arrangement.spacedBy(2.dp)) {
    Header(c, value = stars?.let { tr(S.filter_chip_rating, "rating" to it) })
    Row(
      Modifier.semantics {
        contentDescription = c.name
        stateDescription = value
        progressBarRangeInfo = ProgressBarRangeInfo((stars ?: 0).toFloat(), 0f..5f, 4)
        setProgress { target ->
          val next = target.toInt().coerceIn(0, 5)
          set(next.takeIf { it > 0 })
          true
        }
      }.testTag("value-rating-stars"),
      Arrangement.spacedBy(6.dp),
    ) {
      for (k in 1..5) {
        val lit = stars != null && k <= stars
        val tint = when {
          lit && c.isActive -> colors.onPrimary
          lit -> colors.primary
          c.isActive -> colors.onPrimary.copy(alpha = .4f)
          else -> colors.outlineVariant
        }
        Icon(
          if (lit) Icons.StarFilled else Icons.Star, null,
          Modifier.size(24.dp).clickable(role = Role.Button) { set(if (stars == k) null else k) }.semantics { hideFromAccessibility() }.testTag("value-rating-$k"), tint = tint,
        )
      }
    }
  }
}

// ---- Text

/** One field, and a menu at the header's end to say which text it searches: in the photo, the file name or the description. */
@Composable
private fun TextContent(c: WidgetContext) {
  val colors = MaterialTheme.colorScheme
  var input by rememberSaveable { mutableStateOf(WordsIn.Photo) }
  var menu by remember { mutableStateOf(false) }
  fun valueOf(where: WordsIn) = when (where) {
    WordsIn.Photo -> c.filters.text.ocr
    WordsIn.FileName -> c.filters.text.fileName
    WordsIn.Description -> c.filters.text.description
  }.orEmpty()
  var typed by remember(input) { mutableStateOf(valueOf(input)) }
  val canEdit = !c.state.isQueryMode
  val model by rememberUpdatedState(c.model)
  val now by rememberUpdatedState(typed to input)
  fun apply() {
    val (text, where) = now
    val kept = text.trim().ifEmpty { null }
    model.update { s ->
      val t = s.filters.text
      val next = when (where) {
        WordsIn.Photo -> t.copy(ocr = kept)
        WordsIn.FileName -> t.copy(fileName = kept)
        WordsIn.Description -> t.copy(description = kept)
      }
      if (next == t) s else s.text(next)
    }
  }
  DisposableEffect(Unit) { onDispose { apply() } }
  Column(Modifier.fillMaxSize(), Arrangement.spacedBy(4.dp)) {
    Header(c, end = {
      Box {
        Row(
          Modifier.clip(CircleShape).clickable(role = Role.DropdownList) { menu = true }.padding(start = 4.dp).testTag("widget-text-input"),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(c.words.where(input), color = c.soft, style = VALUE, maxLines = 1)
          Icon(Icons.ArrowDropDown, null, Modifier.size(18.dp), tint = c.soft)
        }
        DropdownMenu(menu, { menu = false }) {
          for (where in WordsIn.entries) {
            val enabled = where == WordsIn.Photo || canEdit
            DropdownMenuItem(
              { Text(c.words.where(where)) },
              {
                apply()
                input = where
                menu = false
              },
              Modifier.testTag("text-input-${where.name}"), enabled = enabled, leadingIcon = { RadioButton(input == where, null, enabled = enabled) },
            )
          }
          // Why two of them are greyed, in the picker's words (iOS `TextPicker`).
          if (!canEdit) {
            Text(
              tr(S.search_mode_text_query_hint), Modifier.widthIn(max = 280.dp).padding(horizontal = 16.dp, vertical = 8.dp).testTag("text-input-hint"),
              color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
            )
          }
        }
      }
    })
    val field = if (c.isActive) colors.onPrimary.copy(alpha = .18f) else colors.surfaceContainerHigh
    Row(
      Modifier.fillMaxWidth().height(24.dp).clip(MaterialTheme.shapes.small).background(field).padding(horizontal = 10.dp),
      Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
    ) {
      Icon(Icons.Search, null, Modifier.size(16.dp), tint = c.soft)
      Box(Modifier.weight(1f), Alignment.CenterStart) {
        if (typed.isEmpty()) Text(c.words.where(input), color = c.soft, style = VALUE, maxLines = 1)
        BasicTextField(
          typed, { typed = it }, Modifier.fillMaxWidth().onFocusChanged { if (!it.isFocused) apply() }.testTag("widget-text-field"), singleLine = true,
          textStyle = VALUE.copy(color = c.ink), cursorBrush = SolidColor(c.ink),
          keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { apply() }),
        )
      }
    }
  }
}
