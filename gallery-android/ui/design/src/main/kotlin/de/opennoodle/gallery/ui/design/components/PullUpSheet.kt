package de.opennoodle.gallery.ui.design.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.OnBackGesture
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Where a [PullUpSheet] rests, as a share of the window's height. */
enum class SheetStop(val fraction: Float) { Half(.56f), Full(.88f) }

/** Where a [PullUpSheet] is going. Its owner may send it to the full stop, as focusing its search field does. */
@Stable
class PullUpSheetState(initial: SheetStop = SheetStop.Half) {
  var stop by mutableStateOf(initial)
}

@Composable
fun rememberPullUpSheetState(initial: SheetStop = SheetStop.Half) = remember { PullUpSheetState(initial) }

/**
 * A standard bottom sheet that leaves what is above it alive: the page above stays visible, scrollable
 * and tappable. Two stops, half and full; it follows the finger on its handle and header 1:1 and settles on `ChromeIn`. Dragged below
 * the half stop or flung down, it closes, and so does Back, which it previews. At most 640 dp wide, centred. No confirm button:
 * what is chosen in it applies at once.
 *
 * [subtitle] is a line under the [title]; [actions] stand at the header's end (Clear, a sort); [pinned] stays under the header while
 * [content] scrolls.
 */
@Composable
fun PullUpSheet(
  title: String,
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
  state: PullUpSheetState = rememberPullUpSheetState(),
  subtitle: String? = null,
  tag: String = "pull-up-sheet",
  /** It starts to close; [onClose] follows once it is gone. */
  onLeave: () -> Unit = {},
  actions: @Composable RowScope.() -> Unit = {},
  pinned: (@Composable () -> Unit)? = null,
  content: @Composable ColumnScope.() -> Unit,
) {
  val policy = LocalMotionPolicy.current
  val scope = rememberCoroutineScope()
  val close by rememberUpdatedState(onClose)
  BoxWithConstraints(modifier.fillMaxSize()) {
    val window = with(LocalDensity.current) { maxHeight.toPx() }
    fun heightOf(stop: SheetStop) = window * stop.fraction
    // Its height in pixels: from nothing to the stop it opens at.
    val height = remember { Animatable(0f) }
    var leaving by remember { mutableStateOf(false) }
    LaunchedEffect(state.stop, window) {
      if (!leaving) height.animateTo(heightOf(state.stop), policy.movement(Spring.ChromeIn))
    }

    fun leave() {
      if (leaving) return
      leaving = true
      onLeave()
      scope.launch {
        height.animateTo(0f, policy.movement(Spring.ChromeIn))
        close()
      }
    }

    fun settle(velocity: Float) {
      val now = height.value
      val half = heightOf(SheetStop.Half)
      val full = heightOf(SheetStop.Full)
      // A fling goes on to the next stop in its way; a slow let-go to the nearest, or away below half of the half stop.
      val target = when {
        velocity > FLING -> if (now > half + 1f) SheetStop.Half else null
        velocity < -FLING -> SheetStop.Full
        now < half / 2 -> null
        abs(now - half) <= abs(now - full) -> SheetStop.Half
        else -> SheetStop.Full
      }
      if (target == null) return leave()
      if (target == state.stop) scope.launch { height.animateTo(heightOf(target), policy.movement(Spring.ChromeIn)) } else state.stop = target
    }

    val drag = rememberDraggableState { delta ->
      scope.launch { height.snapTo((height.value - delta).coerceIn(0f, heightOf(SheetStop.Full))) }
    }
    // Back previews closing: the sheet sinks with the gesture, and comes back where it was if the gesture is cancelled.
    OnBackGesture(BackLayer.Sheet, !leaving) { gesture ->
      val from = height.value
      try {
        gesture.collect { height.snapTo(from * (1f - it.progress * BACK_SINK)) }
      } catch (e: CancellationException) {
        scope.launch { height.animateTo(from, policy.movement(Spring.ChromeIn)) }
        throw e
      }
      leave()
    }
    val closeLabel = tr(S.close)
    Surface(
      Modifier.align(Alignment.BottomCenter).widthIn(max = 640.dp).fillMaxWidth().height(with(LocalDensity.current) { height.value.toDp() })
        .testTag(tag).semantics {
          paneTitle = title
          customActions = listOf(CustomAccessibilityAction(closeLabel) { leave(); true })
        },
      MaterialTheme.shapes.large.copy(bottomStart = CornerSize(0.dp), bottomEnd = CornerSize(0.dp)),
      MaterialTheme.colorScheme.surfaceContainerLow,
      shadowElevation = 3.dp,
    ) {
      Column {
        val dragging = Modifier.draggable(drag, Orientation.Vertical, onDragStopped = { velocity -> settle(velocity) })
        Column(dragging.fillMaxWidth()) {
          Box(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 10.dp), Alignment.Center) {
            Spacer(Modifier.size(32.dp, 4.dp).background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .4f), CircleShape))
          }
          Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
              Text(
                title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
              )
              if (subtitle != null) {
                Text(
                  subtitle, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = 1,
                )
              }
            }
            Row(Modifier.heightIn(min = 48.dp), Arrangement.End, Alignment.CenterVertically, actions)
          }
        }
        if (pinned != null) Box(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp)) { pinned() }
        Column(Modifier.fillMaxWidth().weight(1f), content = content)
      }
    }
  }
}

/**
 * The search field pinned under a [PullUpSheet]'s header: focusing it takes the sheet to its full stop, so the list stays above
 * the keyboard.
 */
@Composable
fun SheetSearchField(value: String, onChange: (String) -> Unit, placeholder: String, sheet: PullUpSheetState, modifier: Modifier = Modifier, tag: String = "sheet-search") {
  val colors = MaterialTheme.colorScheme
  Row(
    modifier.fillMaxWidth().heightIn(min = 56.dp).background(colors.surfaceContainerHigh, CircleShape).padding(horizontal = 16.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
  ) {
    Icon(Icons.Search, null, Modifier.size(24.dp), tint = colors.onSurfaceVariant)
    Box(Modifier.weight(1f), Alignment.CenterStart) {
      if (value.isEmpty()) Text(placeholder, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
      BasicTextField(
        value, onChange,
        Modifier.fillMaxWidth().testTag(tag).semantics { contentDescription = placeholder }
          .onFocusChanged { if (it.isFocused) sheet.stop = SheetStop.Full },
        singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface), cursorBrush = SolidColor(colors.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
      )
    }
    if (value.isNotEmpty()) RoundButton(Icons.Close, tr(S.clear), "$tag-clear", Modifier.size(40.dp)) { onChange("") }
  }
}

/** Pixels a second: faster is a fling. */
private const val FLING = 1_200f

/** How far a back gesture takes the sheet down before it is let go. */
private const val BACK_SINK = .35f
