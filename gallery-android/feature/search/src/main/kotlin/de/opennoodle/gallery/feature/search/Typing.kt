package de.opennoodle.gallery.feature.search

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.rest.search.FieldToken
import de.opennoodle.gallery.core.rest.search.OpenSearch
import de.opennoodle.gallery.core.rest.search.PersonFace
import de.opennoodle.gallery.core.rest.search.Query
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.TypingContext
import de.opennoodle.gallery.core.rest.search.TypingEffect
import de.opennoodle.gallery.core.rest.search.TypingIcon
import de.opennoodle.gallery.core.rest.search.TypingItem
import de.opennoodle.gallery.core.rest.search.TypingModel
import de.opennoodle.gallery.core.rest.search.TypingSection
import de.opennoodle.gallery.core.rest.search.TypingWords
import de.opennoodle.gallery.core.rest.search.WidgetText
import de.opennoodle.gallery.core.rest.search.hasScopeControl
import de.opennoodle.gallery.core.rest.search.remove
import de.opennoodle.gallery.core.rest.search.tokens
import de.opennoodle.gallery.ui.design.components.Face
import de.opennoodle.gallery.ui.design.components.FacePicture
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.PillButton
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring

// Typing in the field (search spec 4.4, 5.2, A4, D6; iOS `TypingPanel.swift`, `SearchViews.swift`): the field's tokens and text, the
// panel standing on the field over the keyboard, and its prefix chips. The panel names no source: it draws the sections the
// registry gives, each by its style and each row by its icon.

/** The name of an album's or a space's page, lent by App for the scope pill (4.7); null while it is not known. */
val LocalSearchScopeName = staticCompositionLocalOf<@Composable (SearchScope) -> String?> { { it.name } }

/** Symbols typing's rows name that are not search's own: the selection's actions, lent by App from their bar (21i). */
val LocalTypingSymbols = staticCompositionLocalOf<(String) -> ImageVector?> { { null } }

/** Albums' and spaces' covers, lent by App: a cover photo's id and the side in pixels. Without them a cover is its colour. */
val LocalSearchCovers = staticCompositionLocalOf<(String, Int) -> FacePicture?> { { _, _ -> null } }

/**
 * What the field and the panel share: the typing model, whether typing is open (the field has the focus), the field's text and
 * the suggestion flying into the field.
 */
@Stable
internal class TypingUi(val model: TypingModel) {
  /** The field has the focus: the panel stands where the quick bar was, and ✕ hides the keyboard. */
  var isOpen by mutableStateOf(false)

  /**
   * The text as the field holds it, after [MARK]. A deletion of the mark is Backspace at the start of the text, whatever keyboard
   * sent it: soft keyboards often send nothing for Backspace in an empty field (5.2, D6).
   */
  val field = TextFieldState("$MARK${model.text.value}", TextRange(1 + model.text.value.length))

  val focus = FocusRequester()

  /** A picked suggestion on its way into the field (4.6). */
  var flight by mutableStateOf<Flight?>(null)

  /** Where the field's text begins, in the window: where a suggestion lands. */
  var landing: Rect? = null

  /** The model's text in the field: a row emptied it, More actions typed `>`. What the user types went the other way at once. */
  fun show(text: String) {
    if (field.text.toString() != "$MARK$text") field.setTextAndPlaceCursorAtEnd("$MARK$text")
  }

  /** A prefix in front of what is typed, in place of one already there (A4). */
  fun prefix(char: Char) {
    val now = model.text.value
    val rest = if (now.firstOrNull()?.let { c -> model.registry.prefixes.any { it.char == c } } == true) now.substring(1) else now
    model.type("$char$rest")
  }

  companion object {
    /** Leads the field's text, never shown: a zero-width space. */
    const val MARK = '​'
  }
}

/** A suggestion's name and picture, from its row to the field. */
internal class Flight(val text: String, val icon: TypingIcon, val from: Rect)

/**
 * Keeps [TypingUi.MARK] in front, the cursor after it, and tells the model each edit at once. Its deletion with nothing typed after
 * it is Backspace in empty text: [backspaced]. A deletion at the start of a text is nothing.
 */
internal class StartMark(private val typed: (String) -> Unit, private val backspaced: () -> Unit) : InputTransformation {
  override fun TextFieldBuffer.transformInput() {
    if (length == 0 || charAt(0) != TypingUi.MARK) {
      val original = originalText
      val onlyMark = original.length == length + 1 && original.firstOrNull() == TypingUi.MARK && original.substring(1) == asCharSequence().toString()
      if (onlyMark && length > 0) {
        revertAllChanges()
        return
      }
      if (onlyMark) backspaced()
      replace(0, 0, TypingUi.MARK.toString())
    }
    if (selection.start < 1 || selection.end < 1) selection = TextRange(maxOf(1, selection.start), maxOf(1, selection.end))
    typed(asCharSequence().substring(1))
  }
}

/** A token as the field shows it: a filter's value, or the "…" text, or the photo searched for photos like it. */
internal class ShownToken(val key: String, val text: String, val token: FieldToken?, val tag: String, val symbol: ImageVector?, val face: PersonFace?)

/** The field's tokens (4.1): one per active filter in the catalogue's order, then the query; never the page's own (4.4). */
internal fun fieldTokens(state: SearchState, scope: SearchScope, words: Words): List<ShownToken> {
  val shown = state.tokens(scope).map { token ->
    ShownToken(
      "${token.widget.wire}|${token.id}", words.text(token.text), token, "search-token-${token.widget.wire}-${token.id}", token.widget.descriptor.symbol.icon(),
      token.face,
    )
  }
  return when (val query = state.query) {
    is Query.Text -> shown + ShownToken(QUERY, "“${query.text}”", null, "search-token", Icons.Search, null)
    is Query.SimilarTo -> shown + ShownToken(QUERY, words.similarTo, null, "search-token", Icons.Image, null)
    Query.None -> shown
  }
}

private const val QUERY = "query"

/** A token out of the search: its value, or the query. */
internal fun SearchState.without(token: ShownToken): SearchState = token.token?.let { remove(it) } ?: clearQuery()

/** A symbol of 4.6 by its name in `Icons.kt`, as typing names them (`TypingIcon.Symbol`, an action's icon). Null: none drawn. */
internal fun typingSymbol(name: String): ImageVector? = when (name) {
  "History" -> Icons.History
  "Search" -> Icons.Search
  "MoreHoriz" -> Icons.MoreHoriz
  "PhotoLibrary" -> Icons.PhotoLibrary
  "PhotoAlbum" -> Icons.AlbumsOutline
  "Spaces" -> Icons.Spaces
  "Person" -> Icons.Person
  "LocationOn" -> Icons.LocationOn
  "Favorite" -> Icons.Favorite
  "Archive" -> Icons.Archive
  "Videocam" -> Icons.Videocam
  "AddCircle" -> Icons.AddCircle
  "SelectAll" -> Icons.SelectAll
  "Slideshow" -> Icons.Slideshow
  "Settings" -> Icons.Settings
  "Delete" -> Icons.Delete
  "Backup" -> Icons.Backup
  "Map" -> Icons.Map
  "Close" -> Icons.Close
  "Check" -> Icons.Check
  else -> null
}

/** Typing told of the open search: a row changes it, and names are matched in the reader's words (6.1). */
@Composable
internal fun FollowTyping(model: SearchModel, typing: TypingModel, words: Words) {
  DisposableEffect(model, typing) {
    typing.change = model::update
    onDispose { }
  }
  SideEffect { typing.words = TypingWords({ words.typingText(it) }, words.monthNames) }
}

/** What typing matches against now, read so that the panel follows every change of it. Only what is loaded: no request (6.1). */
@Composable
internal fun rememberTypingContext(model: SearchModel, typing: TypingModel, selected: Int): TypingContext {
  val state by model.state.collectAsStateWithLifecycle()
  val options by model.options.collectAsStateWithLifecycle()
  val server by model.core.capabilities.collectAsStateWithLifecycle()
  val total by model.total.collectAsStateWithLifecycle()
  val online by model.online.collectAsStateWithLifecycle()
  val recents by typing.recents.collectAsStateWithLifecycle()
  val scopes by typing.scopes.collectAsStateWithLifecycle()
  val panel by typing.panel.collectAsStateWithLifecycle()
  val back by typing.wayBack.collectAsStateWithLifecycle()
  return remember(model, typing, state, options, server, total, online, recents, scopes, panel, selected, back) {
    typing.context(OpenSearch(model.scope, state), options, server ?: SearchModel.UNREAD, selected, total, model.scope.fixedPerson(), isOffline = !online, back = back)
  }
}

/**
 * The field's insides (4.1, 4.4): the tokens and the text in one row that scrolls sideways when full, the placeholder while both are
 * empty. A tap on a token selects it; a second tap or its ✕ takes it away. Backspace in empty text selects the last token, and a
 * second Backspace takes the selected one away. Return runs the one exact row, else photos that look like the text (6.1).
 */
@Composable
internal fun TypingField(model: SearchModel, ui: TypingUi, selected: Int, hide: () -> Unit, modifier: Modifier = Modifier) {
  val words = Words(LocalStrings.current)
  val haptics = LocalHaptics.current
  val typing = ui.model
  val state by model.state.collectAsStateWithLifecycle()
  val text by typing.text.collectAsStateWithLifecycle()
  val context = rememberTypingContext(model, typing, selected)
  FollowTyping(model, typing, words)
  LaunchedEffect(ui) { typing.text.collect { ui.show(typing.text.value) } }
  val tokens = fieldTokens(state, model.scope, words)
  var chosen by remember { mutableStateOf<String?>(null) }
  if (chosen != null && tokens.none { it.key == chosen }) chosen = null
  val latest by androidx.compose.runtime.rememberUpdatedState(tokens)
  fun take(token: ShownToken) {
    haptics.play(Haptic.Tick)
    chosen = null
    model.update { it.without(token) }
  }
  val keep = remember(ui) {
    StartMark(typed = { if (it.isNotEmpty()) chosen = null; typing.type(it) }, backspaced = {
      // Backspace in empty text selects the last token first, and takes it on the next press (owner, 2026-12-06).
      val all = latest
      val picked = all.firstOrNull { it.key == chosen }
      if (picked != null) take(picked) else all.lastOrNull()?.let { haptics.play(Haptic.Tick); chosen = it.key }
    })
  }
  val colors = MaterialTheme.colorScheme
  val scroll = rememberScrollState()
  // Typing, the row shows its end, where the text is; at rest, its first tokens.
  LaunchedEffect(tokens.size, text, ui.isOpen) { scroll.animateScrollTo(if (ui.isOpen || text.isNotEmpty()) scroll.maxValue else 0) }
  BoxWithConstraints(modifier) {
    val room = constraints.maxWidth
    Layout(
      content = {
        // The scope pill (4.7, table 1): where an album or a space is searched. It types `/` and opens typing, for the albums and
        // spaces the search can move to and the way back. Its name goes once a token stands beside it, and at large text.
        if (model.scope.hasScopeControl) {
          val scope = model.scope
          val name = words.scopeName(scope, LocalSearchScopeName.current(scope))
          val large = LocalDensity.current.fontScale >= 1.5f
          val shown = name.takeIf { tokens.isEmpty() && !large }
          PillButton(shown, if (scope is SearchScope.Space) Icons.Spaces else Icons.AlbumsOutline, name, "search-scope") {
            haptics.play(Haptic.Tick)
            typing.type("/")
            ui.focus.requestFocus()
          }
        }
        for (token in tokens) TokenChip(token, token.key == chosen, words, { if (chosen == token.key) take(token) else chosen = token.key }) { take(token) }
        Box(Modifier.onGloballyPositioned { ui.landing = it.boundsInRoot() }, contentAlignment = Alignment.CenterStart) {
          if (text.isEmpty() && tokens.isEmpty()) {
            Text(
              words.hint(model.scope, selected = selected), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge, maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
          BasicTextField(
            ui.field,
            Modifier.fillMaxWidth().testTag("search-field").focusRequester(ui.focus).onFocusChanged { ui.isOpen = it.isFocused },
            inputTransformation = keep,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(colors.primary),
            keyboardOptions = KeyboardOptions(
              capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = androidx.compose.ui.text.input.ImeAction.Search,
            ),
            onKeyboardAction = {
              // Something ran: the keyboard goes and the results show. Nothing typed closes typing too; a prefix with nothing exact stays.
              val ran = typing.returnKey(context)
              if (ran || typing.text.value.isBlank()) hide()
            },
            lineLimits = TextFieldLineLimits.SingleLine,
          )
        }
      },
      modifier = Modifier.horizontalScroll(scroll),
    ) { measurables, _ ->
      val gap = 6.dp.roundToPx()
      val chips = measurables.dropLast(1).map { it.measure(Constraints()) }
      val used = chips.sumOf { it.width + gap }
      val width = maxOf(room - used, 96.dp.roundToPx())
      val field = measurables.last().measure(Constraints(minWidth = width, maxWidth = width))
      val height = maxOf(field.height, chips.maxOfOrNull { it.height } ?: 0)
      layout(used + width, height) {
        var x = 0
        for (chip in chips) {
          chip.placeRelative(x, (height - chip.height) / 2)
          x += chip.width + gap
        }
        field.placeRelative(x, (height - field.height) / 2)
      }
    }
  }
}

/** A token (10.4): 32 dp, 8 corners, an `outlineVariant` frame, its 18 dp symbol or face, its name and a close. */
@Composable
internal fun TokenChip(token: ShownToken, chosen: Boolean, words: Words, onTap: () -> Unit, onRemove: () -> Unit) {
  val remove = words.remove(token.text)
  InputChip(
    selected = chosen, onClick = onTap,
    label = { Text(token.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp)) },
    leadingIcon = {
      val face = token.face
      if (face != null) {
        Face(token.text, false, 18.dp, LocalSearchFaces.current(face, with(LocalDensity.current) { 18.dp.roundToPx() }))
      } else {
        token.symbol?.let { Icon(it, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
      }
    },
    trailingIcon = {
      Icon(Icons.Close, null, Modifier.size(18.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = remove, onClick = onRemove).testTag("${token.tag}-remove"))
    },
    border = InputChipDefaults.inputChipBorder(enabled = true, selected = chosen, borderColor = MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier.testTag(token.tag).semantics { customActions = listOf(CustomAccessibilityAction(remove) { onRemove(); true }) },
  )
}

/**
 * The typing panel (4.4, 10.4): a `surfaceContainerHigh` card standing on the field, with no scrim, drawing the sections the
 * registry gives, and the prefix chips at its foot (A4). While it shows, typing follows the albums and spaces it moves to; when it
 * goes, they are let go (`TypingModel.open`, `close`; owner, 2026-12-06).
 */
@Composable
internal fun TypingPanel(model: SearchModel, ui: TypingUi, selected: Int, modifier: Modifier = Modifier) {
  val typing = ui.model
  DisposableEffect(typing) {
    typing.open()
    onDispose { typing.close() }
  }
  val words = Words(LocalStrings.current)
  val policy = LocalMotionPolicy.current
  val haptics = LocalHaptics.current
  val context = rememberTypingContext(model, typing, selected)
  val text by typing.text.collectAsStateWithLifecycle()
  val sections = remember(context, text) { typing.sections(context) }
  // An add or a create on its way: the panel waits for it (4.4).
  val acting by typing.isActing.collectAsStateWithLifecycle()
  val colors = MaterialTheme.colorScheme
  fun perform(item: TypingItem, effect: TypingEffect, from: Rect?) {
    if (acting) return
    haptics.play(Haptic.Tick)
    // A filter or a recent flies into the field (4.6).
    if (from != null && (effect is TypingEffect.AddFilter || effect is TypingEffect.Recall)) ui.flight = Flight(words.typing(item.title), item.icon, from)
    typing.perform(effect, context)
  }
  Surface(
    modifier.padding(horizontal = 12.dp).fillMaxWidth().testTag("search-typing"), MaterialTheme.shapes.large, colors.surfaceContainerHigh,
    shadowElevation = 9.dp, border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .35f)),
  ) {
    Column {
      AnimatedContent(
        sections, Modifier.weight(1f, fill = false), contentKey = { shown -> shown.map { it.id } },
        transitionSpec = { fadeIn(policy.fade(Duration.Quick)) togetherWith fadeOut(policy.fade(Duration.Quick)) using SizeTransform(clip = false) },
        label = "sections",
      ) { shown ->
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 8.dp)) {
          for (section in shown) Section(section, words, context, typing, acting, ::perform)
        }
      }
      HorizontalDivider(color = colors.outlineVariant)
      PrefixChips(ui, words)
    }
  }
}

@Composable
private fun Section(
  section: TypingSection, words: Words, context: TypingContext, typing: TypingModel, acting: Boolean, perform: (TypingItem, TypingEffect, Rect?) -> Unit,
) {
  val selected = context.selected
  val colors = MaterialTheme.colorScheme
  val title = section.title
  if (title != null) {
    Row(Modifier.fillMaxWidth().padding(start = if (section.canClose) 4.dp else 16.dp, end = 4.dp, top = 8.dp).heightIn(min = 24.dp), verticalAlignment = Alignment.CenterVertically) {
      if (section.canClose) {
        // A picker's way back to the list ("‹ Add 12 photos to").
        RoundButton(Icons.Back, words.back, "search-panel-back") { if (!acting) typing.perform(TypingEffect.ClosePanel, context) }
        Text(words.typing(title), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium))
        if (acting) {
          Spacer(Modifier.size(8.dp))
          androidx.compose.material3.CircularProgressIndicator(Modifier.size(18.dp).testTag("search-acting"), strokeWidth = 2.dp)
        }
      } else {
        Text(
          words.typing(title), Modifier.padding(vertical = 4.dp).semantics { heading() }, color = colors.primary,
          style = MaterialTheme.typography.labelMedium,
        )
      }
      Spacer(Modifier.weight(1f))
      if (section.canClear) QuietButton(words.clear, "search-recent-clear") { typing.clearRecents() }
    }
  }
  when (section.style) {
    TypingSection.Style.Card -> for (item in section.items) TopHit(item, words, selected, perform)
    TypingSection.Style.List, TypingSection.Style.Form -> for (item in section.items) TypingRow(item, words, selected, perform)
  }
}

/**
 * One row (10.4): 60 dp, its symbol, face or cover, its name and line, then a ✓ while chosen, its count, and the Return hint on the
 * row Return runs. "+ N" puts the selection straight into an album or a space.
 */
@Composable
internal fun TypingRow(item: TypingItem, words: Words, selected: Int, perform: (TypingItem, TypingEffect, Rect?) -> Unit) {
  val colors = MaterialTheme.colorScheme
  var bounds by remember { mutableStateOf<Rect?>(null) }
  val title = words.typing(item.title)
  Row(
    Modifier.fillMaxWidth().heightIn(min = 60.dp).clip(MaterialTheme.shapes.medium).onGloballyPositioned { bounds = it.boundsInRoot() }
      .clickable(item.primary != null, onClickLabel = if (item.isReturn) words.returnHint else null, role = Role.Button) { item.primary?.let { perform(item, it, bounds) } }
      .alpha(if (item.isGreyed) .38f else 1f).padding(horizontal = 16.dp, vertical = 6.dp).testTag("typing-${item.id}")
      .semantics { if (item.isChosen) this.selected = true },
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
  ) {
    TypingIconView(item.icon, title, 40.dp)
    Column(Modifier.weight(1f)) {
      Text(
        title, color = if (item.isDestructive) colors.error else colors.onSurface, style = MaterialTheme.typography.bodyLarge, maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
      item.subtitle?.let { Text(words.typing(it), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
    if (item.isChosen) Icon(Icons.Check, null, Modifier.size(18.dp), tint = colors.primary)
    item.count?.let { Text(words.number(it), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum")) }
    if (item.isReturn) Icon(Icons.KeyboardReturn, null, Modifier.size(18.dp).testTag("typing-return"), tint = colors.onSurfaceVariant)
    val add = item.secondary.firstOrNull()
    if (add != null && selected > 0) {
      SecondButton(
        words.number(selected), { perform(item, add, null) }, Modifier.height(32.dp).testTag("typing-add-${item.id}").semantics { contentDescription = words.addCount(selected) },
        icon = Icons.Add, fill = false, small = true,
      )
    }
  }
}

/** The top hit (4.4, 10.4): the album's or space's cover, name, kind and count, Search in it, and Add N with photos selected. */
@Composable
private fun TopHit(item: TypingItem, words: Words, selected: Int, perform: (TypingItem, TypingEffect, Rect?) -> Unit) {
  val colors = MaterialTheme.colorScheme
  val title = words.typing(item.title)
  Column(
    Modifier.padding(horizontal = 4.dp, vertical = 4.dp).fillMaxWidth().clip(MaterialTheme.shapes.medium).background(colors.surfaceContainerLowest).padding(12.dp)
      .testTag("typing-${item.id}"),
  ) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
      TypingIconView(item.icon, title, 56.dp)
      Column(Modifier.weight(1f).semantics(mergeDescendants = true) { }) {
        Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), maxLines = 2, overflow = TextOverflow.Ellipsis)
        item.subtitle?.let { Text(words.typing(it), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum")) }
      }
    }
    Row(Modifier.padding(top = 12.dp).fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
      if (item.isHere) {
        Text(words.searchingHere, Modifier.testTag("search-top-hit-here"), color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
      } else {
        MainButton(
          words.searchInIt, { item.primary?.let { perform(item, it, null) } }, Modifier.weight(1f).testTag("search-top-hit"), enabled = item.primary != null,
          icon = Icons.Search, small = true,
        )
      }
      val add = item.secondary.firstOrNull()
      if (add != null && selected > 0) {
        SecondButton(words.addCount(selected), { perform(item, add, null) }, Modifier.weight(1f).testTag("search-top-hit-add"), icon = Icons.Add, small = true)
      }
    }
  }
}

/** A row's picture: a symbol, a face, or a cover (albums in `shapes.small`, spaces round). */
@Composable
private fun TypingIconView(icon: TypingIcon, name: String, side: Dp) {
  val colors = MaterialTheme.colorScheme
  when (icon) {
    is TypingIcon.Symbol -> Box(Modifier.size(24.dp), Alignment.Center) { (typingSymbol(icon.name) ?: LocalTypingSymbols.current(icon.name))?.let { Icon(it, null, Modifier.size(24.dp), tint = colors.onSurfaceVariant) } }
    is TypingIcon.Widget -> Icon(icon.symbol.icon(), null, Modifier.size(24.dp), tint = colors.onSurfaceVariant)
    is TypingIcon.Face -> {
      val px = with(LocalDensity.current) { side.roundToPx() }
      Face(name, icon.isPet, side, icon.face?.let { LocalSearchFaces.current(it, px) })
    }
    is TypingIcon.Cover -> Cover(icon.cover, icon.color, icon.isSpace, side)
  }
}

/** An album's or a space's cover photo, or its colour while it has none. */
@Composable
private fun Cover(cover: String?, color: Long, isSpace: Boolean, side: Dp) {
  val colors = MaterialTheme.colorScheme
  val shape = if (isSpace) CircleShape else MaterialTheme.shapes.small
  val px = with(LocalDensity.current) { side.roundToPx() }
  val picture = cover?.let { LocalSearchCovers.current(it, px) }
  var image by remember(picture?.key) { mutableStateOf<ImageBitmap?>(picture?.peek?.invoke()) }
  LaunchedEffect(picture?.key) { if (image == null) image = picture?.load?.invoke() }
  val ground = if (color == 0L) colors.surfaceContainerHighest else Color(color or OPAQUE)
  Box(Modifier.size(side).clip(shape).background(ground), Alignment.Center) {
    val shown = image
    if (shown != null) {
      Image(shown, null, Modifier.size(side), contentScale = ContentScale.Crop)
    } else {
      Icon(if (isSpace) Icons.Spaces else Icons.AlbumsOutline, null, Modifier.size(side / 2), tint = colors.onSurfaceVariant)
    }
  }
}

private const val OPAQUE = 0xFF000000L

/**
 * The prefix chips at the foot of the panel (A4, 10.4): "@ People · # Tags · / Albums · > Actions", spread across; a tap puts the
 * prefix in front of what is typed. At large text only the characters show; TalkBack reads the names.
 */
@Composable
private fun PrefixChips(ui: TypingUi, words: Words) {
  val colors = MaterialTheme.colorScheme
  val haptics = LocalHaptics.current
  val large = LocalDensity.current.fontScale >= 1.5f
  Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
    for (prefix in ui.model.registry.prefixes) {
      val label = words.typingKey(prefix.label)
      Row(
        Modifier.height(32.dp).clip(MaterialTheme.shapes.small).border(1.dp, colors.outlineVariant, MaterialTheme.shapes.small)
          .clickable(role = Role.Button) {
            haptics.play(Haptic.Tick)
            ui.prefix(prefix.char)
          }
          .padding(horizontal = 8.dp).testTag("search-prefix-${prefix.char}").semantics(mergeDescendants = true) { contentDescription = "${prefix.char} $label" },
        Arrangement.spacedBy(2.dp), Alignment.CenterVertically,
      ) {
        Text("${prefix.char}", color = colors.primary, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold))
        if (!large) Text(label, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelLarge, maxLines = 1)
      }
    }
  }
}

/** A picked suggestion flying from its row into the field, as a token would stand there (4.6), on `Spring.ChromeIn`. */
@Composable
internal fun FlightLayer(ui: TypingUi) {
  val flight = ui.flight ?: return
  val policy = LocalMotionPolicy.current
  val progress = remember(flight) { Animatable(0f) }
  var origin by remember { mutableStateOf(Offset.Zero) }
  LaunchedEffect(flight) {
    progress.animateTo(1f, policy.movement(Spring.ChromeIn))
    if (ui.flight === flight) ui.flight = null
  }
  val to = ui.landing?.topLeft ?: flight.from.topLeft
  Box(Modifier.onGloballyPositioned { origin = it.boundsInRoot().topLeft }) {
    Row(
      Modifier.offset {
        val at = lerp(flight.from.topLeft, to, progress.value) - origin
        IntOffset(at.x.toInt(), at.y.toInt())
      }.graphicsLayer { alpha = 1f - progress.value * .6f }.height(32.dp).clip(MaterialTheme.shapes.small)
        .background(MaterialTheme.colorScheme.secondaryContainer).padding(horizontal = 8.dp).testTag("search-flight"),
      Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
    ) {
      when (val icon = flight.icon) {
        is TypingIcon.Widget -> Icon(icon.symbol.icon(), null, Modifier.size(18.dp))
        is TypingIcon.Symbol -> typingSymbol(icon.name)?.let { Icon(it, null, Modifier.size(18.dp)) }
        else -> Unit
      }
      Text(flight.text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
  }
}
