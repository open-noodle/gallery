package de.opennoodle.gallery.ui.design.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import de.opennoodle.gallery.ui.design.shell.LocalTabRoot
import de.opennoodle.gallery.ui.design.shell.LocalTitleSlot
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics

/** Rows that belong together, on one rounded ground. */
@Composable
fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
  Column(modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceContainerHigh), content = content)
}

/** The heading of a [Group]. */
@Composable
fun GroupHeading(text: String, modifier: Modifier = Modifier) {
  Text(
    text, modifier.padding(start = 6.dp, top = 22.dp, bottom = 8.dp).semantics { heading() },
    style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold),
  )
}

/**
 * Leads somewhere. One thing to read. [danger] when it removes something: red, last, after a divider. [selected] not null: one of
 * a list beside what it shows, as a tab. Without an [icon] it is a value of a list (search's pickers). [keepsWords]: the [trailing]
 * goes under the label where a word of it would not fit beside it, as at large text.
 */
@Composable
fun ActionRow(
  icon: ImageVector?, label: String, tag: String, modifier: Modifier = Modifier, sub: String? = null, enabled: Boolean = true, tint: Color = Color.Unspecified,
  danger: Boolean = false, selected: Boolean? = null, trailing: (@Composable () -> Unit)? = null, leading: (@Composable () -> Unit)? = null,
  keepsWords: Boolean = false, onClick: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val ink = if (danger) colors.error else Color.Unspecified
  Row(
    modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(tag)
      .then(
        if (selected == null) Modifier.clickable(enabled, role = Role.Button, onClick = onClick)
        else Modifier.then(if (selected) Modifier.background(colors.secondaryContainer) else Modifier).selectable(selected, enabled, Role.Tab, onClick = onClick),
      )
      .alpha(if (enabled) 1f else .5f).padding(start = 18.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    // A picture in the icon's place, such as a cover.
    if (leading != null) leading()
    else if (icon != null) Icon(icon, null, Modifier.size(24.dp), tint = if (danger) ink else if (tint == Color.Unspecified) colors.onSurfaceVariant else tint)
    // Without an icon, a value of a list: the label begins at the row's edge.
    val style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium)
    val start = if (leading != null) 14.dp else if (icon != null) 18.dp else 0.dp
    val texts: @Composable (Modifier) -> Unit = { at ->
      Column(at.padding(start = start, end = GAP)) {
        Text(label, color = ink, style = style)
        if (sub != null) Text(sub, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
      }
    }
    if (keepsWords && trailing != null) {
      val measurer = rememberTextMeasurer()
      val word = remember(measurer, label, style) { label.split(' ').maxOf { measurer.measure(it, style, softWrap = false).size.width } }
      BesideOrUnder({ word + (start + GAP).roundToPx() }, Modifier.weight(1f), { texts(Modifier) }, { Row(verticalAlignment = Alignment.CenterVertically) { trailing() } })
    } else {
      texts(Modifier.weight(1f))
      trailing?.invoke()
    }
  }
}

/** Between a row's texts and what stands at its end. */
private val GAP = 10.dp

/** [end] at the end of [texts], beside them; under them where that would leave them less than [needs]. */
@Composable
private fun BesideOrUnder(needs: Density.() -> Int, modifier: Modifier, texts: @Composable () -> Unit, end: @Composable () -> Unit) =
  Layout(listOf(texts, end), modifier) { (first, second), constraints ->
    val width = constraints.maxWidth
    val last = second.single().measure(Constraints(maxWidth = width))
    val isUnder = width - last.width < needs()
    val name = first.single().measure(Constraints(maxWidth = if (isUnder) width else width - last.width))
    val height = if (isUnder) name.height + last.height else maxOf(name.height, last.height)
    layout(width, height) {
      name.placeRelative(0, if (isUnder) 0 else (height - name.height) / 2)
      last.placeRelative(width - last.width, if (isUnder) name.height else (height - last.height) / 2)
    }
  }

/** Switched by a tap anywhere on it. Without an [icon] the label begins at the row's edge. */
@Composable
fun SwitchRow(
  icon: ImageVector?, label: String, sub: String?, on: Boolean, tag: String, modifier: Modifier = Modifier, enabled: Boolean = true, onChange: (Boolean) -> Unit,
) {
  val haptics = LocalHaptics.current
  Row(
    modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(tag).toggleable(on, enabled, Role.Switch) {
      haptics.play(if (it) Haptic.ToggleOn else Haptic.ToggleOff)
      onChange(it)
    }.alpha(if (enabled) 1f else .5f).padding(start = 18.dp, end = 14.dp, top = 10.dp, bottom = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (icon != null) Icon(icon, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Column(Modifier.weight(1f).padding(start = if (icon != null) 18.dp else 0.dp, end = 12.dp)) {
      Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
      if (sub != null) Text(sub, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
    Switch(on, null, Modifier.clearAndSetSemantics { }, enabled = enabled)
  }
}

/** An icon action in a header or over photos ([tint] `OnPhoto.content` there). */
@Composable
fun RoundButton(
  icon: ImageVector, label: String, tag: String, modifier: Modifier = Modifier, tint: Color = Color.Unspecified, enabled: Boolean = true, onClick: () -> Unit,
) {
  val source = remember { MutableInteractionSource() }
  Box(
    modifier.size(48.dp).testTag(tag).focusRing(source, CircleShape).pressed(source, Press.Control).clip(CircleShape)
      .clickable(source, null, enabled, role = Role.Button, onClick = onClick).alpha(if (enabled) 1f else .38f).semantics { contentDescription = label },
    Alignment.Center,
  ) { Icon(icon, null, Modifier.size(24.dp), tint = if (tint == Color.Unspecified) LocalContentColor.current else tint) }
}

/** Above the status bar's end, and below the bar of a [LargePage]. As a tab's first page, below the shell's header. */
@Composable
fun largePageTop(): Dp = LocalTabRoot.current?.room?.top ?: (WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding() + 84.dp)

/** As a tab's first page, above the dock. */
@Composable
fun largePageBottom(): Dp = LocalTabRoot.current?.room?.bottom ?: (WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding() + 24.dp)

/**
 * A page with a large title that its content scrolls beneath. [content] leaves [largePageTop] free. [overCover], 0 to 1: how much
 * the bar stands over a photo at the top of the content, where it has no band and its words and buttons are [OnPhoto]'s. With
 * [subtitle] the title is smaller, over it.
 */
@Composable
fun LargePage(
  title: String,
  onBack: (() -> Unit)?,
  modifier: Modifier = Modifier,
  actions: @Composable RowScope.() -> Unit = {},
  subtitle: String? = null,
  overCover: Float = 0f,
  content: @Composable BoxScope.() -> Unit,
) {
  val surface = MaterialTheme.colorScheme.surface
  val root = LocalTabRoot.current
  if (root != null) {
    // The first page of a tab: the shell's header has the mark, the tab's name and these actions; back leads to the Library.
    val current by rememberUpdatedState(actions)
    DisposableEffect(root) {
      root.actions = { current() }
      onDispose { root.actions = null }
    }
    Surface(modifier.fillMaxSize(), color = surface) { Box(Modifier.fillMaxSize()) { content() } }
    return
  }
  Surface(modifier.fillMaxSize(), color = surface) { Box(Modifier.fillMaxSize()) {
    content()
    if (overCover < 1f) {
      Box(
        Modifier.fillMaxWidth().height(largePageTop() + 10.dp).graphicsLayer { alpha = 1f - overCover }
          .background(Brush.verticalGradient(0f to surface, .8f to surface, 1f to surface.copy(alpha = 0f))),
      )
    }
    CompositionLocalProvider(LocalContentColor provides lerp(MaterialTheme.colorScheme.onSurface, OnPhoto.content, overCover)) {
      Row(
        Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
          .padding(start = 6.dp, end = 10.dp, top = 8.dp).fillMaxWidth().heightIn(min = 56.dp).testTag("page-bar"),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
      ) {
        if (onBack != null) RoundButton(Icons.Back, tr(S.back), "back", onClick = onBack) else Spacer(Modifier.size(12.dp))
        // The bar has one height at every font size.
        val density = LocalDensity.current
        val slot = LocalTitleSlot.current
        if (slot != null) {
          Box(Modifier.weight(1f).testTag("page-title"), contentAlignment = Alignment.CenterStart) { slot() }
        } else if (subtitle == null) {
          val size = with(density) { minOf(28.sp.toPx(), 31.dp.toPx()).toSp() }
          Text(
            title, Modifier.weight(1f).semantics { heading() }.testTag("page-title"),
            style = MaterialTheme.typography.headlineMedium.copy(fontSize = size, fontWeight = FontWeight.Bold, letterSpacing = (-.4).sp),
            maxLines = 1, overflow = TextOverflow.Ellipsis,
          )
        } else Column(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
          val big = with(density) { minOf(18.sp.toPx(), 21.dp.toPx()).toSp() }
          val small = with(density) { minOf(13.sp.toPx(), 15.dp.toPx()).toSp() }
          Text(title, Modifier.testTag("page-title"), style = MaterialTheme.typography.titleMedium.copy(fontSize = big, fontWeight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
          Text(
            subtitle, Modifier.alpha(.78f).testTag("page-subtitle"), style = MaterialTheme.typography.labelMedium.copy(fontSize = small, fontWeight = FontWeight.SemiBold),
            maxLines = 1, overflow = TextOverflow.Ellipsis,
          )
        }
        actions()
      }
    }
  } }
}
