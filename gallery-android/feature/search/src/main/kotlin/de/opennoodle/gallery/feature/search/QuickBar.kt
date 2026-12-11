package de.opennoodle.gallery.feature.search

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.rest.search.PersonFace
import de.opennoodle.gallery.core.rest.search.SearchQuickBar
import de.opennoodle.gallery.core.rest.search.SearchSymbol
import de.opennoodle.gallery.core.rest.search.SearchWidget
import de.opennoodle.gallery.core.rest.search.SearchWidgetId
import de.opennoodle.gallery.core.rest.search.SearchWidgetState
import de.opennoodle.gallery.ui.design.components.Face
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.delay

/** A widget's symbol (search spec 4.6), drawn by `ui/design`. */
internal fun SearchSymbol.icon(): ImageVector = when (this) {
  SearchSymbol.Person -> Icons.Person
  SearchSymbol.Pets -> Icons.Pets
  SearchSymbol.CalendarToday -> Icons.CalendarToday
  SearchSymbol.LocationOn -> Icons.LocationOn
  SearchSymbol.Sell -> Icons.Sell
  SearchSymbol.LabelOff -> Icons.LabelOff
  SearchSymbol.PhotoCamera -> Icons.Camera
  SearchSymbol.Star -> Icons.Star
  SearchSymbol.StarFilled -> Icons.StarFilled
  SearchSymbol.Favorite -> Icons.Favorite
  SearchSymbol.FavoriteFilled -> Icons.FavoriteFilled
  SearchSymbol.Archive -> Icons.Archive
  SearchSymbol.Image -> Icons.Image
  SearchSymbol.Videocam -> Icons.Videocam
  SearchSymbol.PhotoAlbum -> Icons.AlbumsOutline
  SearchSymbol.Spaces -> Icons.Spaces
  SearchSymbol.DocumentScanner -> Icons.DocumentScanner
}

/**
 * The quick filter bar (search spec 4.1, 10.4): the Filters button, a separator, then the user's quick filters, icons only, as
 * [SearchQuickBar] says. A toggle flips at once, any other opens its picker ([onPicker]). A long press, after the system's timeout,
 * opens the Filters page in edit mode ([onEdit]) and is not also a tap. Icons arrive 35 ms apart when the bar shows.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun QuickBar(
  model: SearchModel, onFilters: () -> Unit, onPicker: (SearchWidgetId) -> Unit, onEdit: () -> Unit, modifier: Modifier = Modifier,
  /** Where the Filters button is in the window, for the Filters page to grow out of it. */
  onFiltersAt: (Rect) -> Unit = {},
) {
  val words = Words(LocalStrings.current)
  val bar by model.quickBar.collectAsStateWithLifecycle()
  val state by model.state.collectAsStateWithLifecycle()
  val colors = MaterialTheme.colorScheme
  val haptics = LocalHaptics.current
  Surface(
    modifier.height(56.dp).testTag("search-quick-bar"), CircleShape, colors.surfaceContainerHigh, shadowElevation = 9.dp,
    border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .35f)),
  ) {
    Row(Modifier.padding(horizontal = 3.dp), verticalAlignment = Alignment.CenterVertically) {
      Arriving(0) { FiltersButton(bar, words, Modifier.onGloballyPositioned { onFiltersAt(it.boundsInRoot()) }) { haptics.play(Haptic.Tick); onFilters() } }
      Spacer(Modifier.padding(horizontal = 4.dp).size(1.dp, 24.dp).background(colors.outlineVariant))
      bar.filters.forEachIndexed { i, shown ->
        Arriving(i + 1) {
          QuickIcon(model, shown, state.filters, words, onEdit) {
            haptics.play(Haptic.Tick)
            val widget = shown.id.descriptor
            if (widget.kind == SearchWidget.Kind.Toggle) model.flip(shown.id) else onPicker(shown.id)
          }
        }
      }
    }
  }
}

/** Each icon arrives a little after the one before it (the catalogue's "Search" row): 35 ms apart, at once with reduced motion. */
@Composable
private fun Arriving(index: Int, content: @Composable () -> Unit) {
  val policy = LocalMotionPolicy.current
  val shown = remember { Animatable(if (policy.reduced) 1f else 0f) }
  LaunchedEffect(Unit) {
    if (shown.value < 1f) {
      delay(index * STAGGER)
      shown.animateTo(1f, policy.movement(Spring.ChromeIn))
    }
  }
  Box(Modifier.graphicsLayer { alpha = shown.value.coerceIn(0f, 1f); scaleX = .6f + .4f * shown.value; scaleY = .6f + .4f * shown.value }) { content() }
}

/** The narrowed symbol; a tonal circle with a count while filters outside the bar are on (D7). */
@Composable
private fun FiltersButton(bar: SearchQuickBar, words: Words, modifier: Modifier, onClick: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  val on = bar.elsewhere > 0
  val policy = LocalMotionPolicy.current
  val fill by animateColorAsState(if (on) colors.secondaryContainer else colors.secondaryContainer.copy(alpha = 0f), policy.fade(Duration.Quick), label = "filters")
  Box(
    modifier.size(48.dp).clip(CircleShape).background(fill).combinedClickable(role = Role.Button, onClick = onClick)
      .semantics {
        contentDescription = words.filters
        stateDescription = if (on) words.activeCount(bar.elsewhere) else ""
      }
      .testTag("search-filters"),
    Alignment.Center,
  ) {
    Icon(Icons.FilterList, null, Modifier.size(24.dp), tint = if (on) colors.onSecondaryContainer else colors.onSurfaceVariant)
    Badge(bar.elsewhere.takeIf { on }, Modifier.align(Alignment.TopEnd))
  }
}

/**
 * One quick filter: its symbol; on, a filled `primary` circle with the active symbol in `onPrimary`, or People's first chosen face
 * ringed in `primary` with a count from two. Greyed where the other filters leave nothing (#910).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QuickIcon(model: SearchModel, shown: SearchWidgetState, filters: de.opennoodle.gallery.core.rest.search.Filters, words: Words, onEdit: () -> Unit, onClick: () -> Unit) {
  val widget = shown.id.descriptor
  val colors = MaterialTheme.colorScheme
  val haptics = LocalHaptics.current
  val policy = LocalMotionPolicy.current
  val face = if (shown.isActive) widget.activeFace(filters) else null
  val filled = shown.isActive && face == null
  val fill by animateColorAsState(if (filled) colors.primary else colors.primary.copy(alpha = 0f), policy.fade(Duration.Quick), label = "quick")
  val name = words.key(widget.name)
  val value = words.values(widget.accessibilityValue(filters))
  val edit = words.editFilters
  Box(
    Modifier.size(48.dp).clip(CircleShape).background(fill)
      .combinedClickable(
        enabled = shown.isEnabled, role = Role.Button, onClick = onClick, hapticFeedbackEnabled = false,
        onLongClick = {
          haptics.play(Haptic.LongPress)
          onEdit()
        },
      )
      .alpha(if (shown.isEnabled) 1f else GREYED)
      .semantics {
        contentDescription = name
        stateDescription = value
        selected = shown.isActive
        role = Role.Button
        customActions = listOf(CustomAccessibilityAction(edit) { onEdit(); true })
      }
      .testTag("quick-${shown.id.wire}"),
    Alignment.Center,
  ) {
    if (face != null) {
      val count = widget.tokens(filters).size
      FaceOf(face, 32.dp, Modifier.border(2.dp, colors.primary, CircleShape))
      Badge(count.takeIf { it >= 2 }, Modifier.align(Alignment.TopEnd))
    } else {
      Icon(widget.symbol(filters).icon(), null, Modifier.size(24.dp), tint = if (filled) colors.onPrimary else colors.onSurfaceVariant)
    }
  }
}

/** A count on a quick icon (10.4): `primary` with a ring of the bar's colour, popping on `Bouncy`. */
@Composable
private fun Badge(count: Int?, modifier: Modifier) {
  val colors = MaterialTheme.colorScheme
  val policy = LocalMotionPolicy.current
  AnimatedVisibility(count != null, modifier.padding(top = 2.dp, end = 2.dp), scaleIn(policy.movement(Spring.Bouncy)) + fadeIn(policy.fade(Duration.Quick)), scaleOut(policy.movement(Spring.Bouncy)) + fadeOut(policy.fade(Duration.Quick))) {
    val n = remember { intArrayOf(0) }.also { if (count != null) it[0] = count }[0]
    Box(
      Modifier.border(2.dp, colors.surfaceContainerHigh, CircleShape).padding(2.dp).clip(CircleShape).background(colors.primary)
        .defaultMinSize(16.dp, 16.dp).padding(horizontal = 4.dp).clearAndSetSemantics { },
      Alignment.Center,
    ) {
      Text("$n", color = colors.onPrimary, style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"))
    }
  }
}

/** A chosen person's face, through the app's pictures ([LocalSearchFaces]). */
@Composable
internal fun FaceOf(face: PersonFace?, size: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier, name: String = "", isPet: Boolean = false) {
  val faces = LocalSearchFaces.current
  val side = with(LocalDensity.current) { size.roundToPx() }
  val picture = remember(face, side, faces) { face?.let { faces(it, side) } }
  Face(name, isPet, size, picture, modifier)
}

/** What a greyed icon or row is drawn at (10.4). */
internal const val GREYED = .38f

private const val STAGGER = 35L
