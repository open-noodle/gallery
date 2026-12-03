package de.opennoodle.gallery.feature.collections

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.ServerListState
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.ui.design.components.Avatar
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring

/** A menu is a window of its own, which does not inherit test tags as resource ids: end-to-end tests find their entries by them. */
internal val ResourceIds: Modifier = Modifier.semantics { testTagsAsResourceId = true }

/** Pictures of what is known by its id. Null for what cannot be had now. */
@Stable
interface CollectionPictures {
  /** [side]: as many pixels as it is shown in. */
  suspend fun photo(asset: RemoteId, side: Int): ImageBitmap?

  /** [version] changes with the picture. */
  suspend fun avatar(user: RemoteId, version: Long): ImageBitmap?

  object None : CollectionPictures {
    override suspend fun photo(asset: RemoteId, side: Int): ImageBitmap? = null
    override suspend fun avatar(user: RemoteId, version: Long): ImageBitmap? = null
  }
}

/** A photo in a box whose size is set, or the shape of one. Says nothing by itself. */
@Composable
internal fun Thumbnail(asset: RemoteId?, pictures: CollectionPictures, shape: Shape, modifier: Modifier = Modifier, ground: Color = MaterialTheme.colorScheme.surfaceContainerHighest) {
  var side by remember { mutableStateOf(0) }
  val picture by produceState<ImageBitmap?>(null, asset, pictures, side > 0) {
    value = if (asset == null || side == 0) null else pictures.photo(asset, side)
  }
  Box(modifier.clip(shape).background(ground).onSizeChanged { side = maxOf(it.width, it.height) }, Alignment.Center) {
    val shown = picture
    when {
      shown != null -> Image(shown, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
      asset == null -> Icon(Icons.PhotosOutline, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}

@Composable
internal fun UserAvatar(user: RemoteId, name: String, color: String?, hasPicture: Boolean, version: Long, pictures: CollectionPictures, size: Dp, modifier: Modifier = Modifier) {
  val picture by produceState<ImageBitmap?>(null, user, version, hasPicture, pictures) {
    value = if (hasPicture) pictures.avatar(user, version) else null
  }
  Avatar(name, color ?: "primary", picture, size, modifier)
}

/** What a page shows of something only the server knows. */
internal sealed interface Content<out T> {
  data object Loading : Content<Nothing>

  /** There is nothing to show instead. */
  data class Missing(val error: AppError) : Content<Nothing>

  /** [staleSince]: when it was read, where it could not be read since, or cannot now. */
  data class Shown<T>(val value: T, val staleSince: Long? = null) : Content<T>
}

internal fun <T> ServerListState<T>.content(isOnline: Boolean = true): Content<T> {
  val value = value
  val error = error
  return when {
    value != null -> Content.Shown(value, readAt?.takeIf { error != null || !isOnline })
    error != null && !isRefreshing -> Content.Missing(error)
    else -> Content.Loading
  }
}

internal val AppError.isServerAway: Boolean
  get() = this == AppError.Offline || this == AppError.Unreachable || this == AppError.LocalNetworkNotAllowed || this == AppError.UnverifiedNetwork

/** A page with a large title, clear of bars and keyboard. */
@Composable
internal fun CollectionPage(
  title: String, onBack: () -> Unit, modifier: Modifier = Modifier, line: String? = null, messages: SnackbarHostState? = null,
  actions: @Composable RowScope.() -> Unit = {}, content: @Composable BoxScope.() -> Unit,
) {
  Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
    Box {
      Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))) {
        PageBar(title, onBack, line, actions)
        Box(Modifier.weight(1f).fillMaxWidth(), content = content)
      }
      if (messages != null) Messages(messages, Modifier.align(Alignment.BottomCenter))
    }
  }
}

@Composable
internal fun PageBar(title: String, onBack: () -> Unit, line: String? = null, actions: @Composable RowScope.() -> Unit = {}) {
  Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 8.dp, bottom = 4.dp).heightIn(min = 56.dp), Arrangement.spacedBy(2.dp), Alignment.CenterVertically) {
    RoundButton(Icons.Back, tr(S.back), "back", onClick = onBack)
    Column(Modifier.weight(1f).padding(start = 4.dp)) {
      Text(title, Modifier.semantics { heading() }.testTag("title"), style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
      if (line != null) Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    actions()
  }
}

@Composable
internal fun Messages(messages: SnackbarHostState, modifier: Modifier = Modifier) {
  SnackbarHost(messages, modifier.testTag("messages").imePadding().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)))
}

/** What a list leaves free below its last row. */
@Composable
internal fun bottomRoom(): Dp = WindowInsets.safeDrawing.union(WindowInsets.ime).asPaddingValues().calculateBottomPadding() + 24.dp

@Composable
internal fun RoundButton(icon: ImageVector, label: String, tag: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  IconButton(onClick, modifier.size(48.dp).testTag(tag).focusRing(source, CircleShape).pressed(source, Press.Control), enabled, interactionSource = source) {
    Icon(icon, label)
  }
}

/** An entry of a menu. Offline, an entry that needs the server says so and does nothing. */
@Composable
internal fun MenuEntry(text: String, icon: ImageVector, tag: String, access: CollectionAccess = CollectionAccess.Allowed, onClick: () -> Unit) {
  if (access == CollectionAccess.Hidden) return
  val enabled = access == CollectionAccess.Allowed
  DropdownMenuItem(
    { Text(text) }, onClick, Modifier.testTag(tag), leadingIcon = { Icon(icon, null) }, enabled = enabled,
    trailingIcon = if (enabled) null else ({ Text(tr(S.offline), style = MaterialTheme.typography.labelMedium) }),
  )
}

/** Instead of a page's content: nothing there yet, or nothing to be had. Comes up once (6.3). */
@Composable
internal fun Note(icon: ImageVector, title: String, text: String?, tag: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
  val policy = LocalMotionPolicy.current
  val rise = remember { Animatable(if (policy.reduced) 1f else 0f) }
  val shown = remember { Animatable(0f) }
  LaunchedEffect(Unit) { rise.animateTo(1f, policy.movement(Spring.Gentle)) }
  LaunchedEffect(Unit) { policy.fading { shown.animateTo(1f, policy.fade()) } }
  Column(
    modifier.fillMaxSize().testTag(tag).verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 40.dp).graphicsLayer {
      alpha = shown.value
      translationY = 8.dp.toPx() * (1 - rise.value)
    },
    Arrangement.Center, Alignment.CenterHorizontally,
  ) {
    Box(Modifier.size(88.dp).clip(RoundedCornerShape(30.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh), Alignment.Center) {
      Icon(icon, null, Modifier.size(38.dp), tint = MaterialTheme.colorScheme.primary)
    }
    Column(Modifier.widthIn(max = 380.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, horizontalAlignment = Alignment.CenterHorizontally) {
      Text(title, Modifier.padding(top = 22.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
      if (text != null) Text(text, Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
    if (action != null) Box(Modifier.padding(top = 20.dp)) { action() }
  }
}

/** Nothing is known of it, and [error] is why. */
@Composable
internal fun MissingNote(error: AppError, failed: String, onRetry: () -> Unit, modifier: Modifier = Modifier) {
  val away = error.isServerAway
  Note(
    if (away) Icons.CloudOff else Icons.Warning, if (away) tr(S.offline) else failed, if (away) tr(S.sharing_needs_server) else null,
    if (away) "offline" else "failed", modifier,
  ) { OutlinedButton(onRetry, Modifier.heightIn(min = 48.dp).testTag("retry")) { Text(tr(S.retry)) } }
}

/** The one quiet mark that says why things are as they were (4.12). */
@Composable
internal fun OfflineMark() {
  Icon(Icons.CloudOff, tr(S.offline), Modifier.padding(horizontal = 8.dp).size(20.dp).testTag("offline"), tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The shape of rows to come, at rest. */
@Composable
internal fun SkeletonRows(rowHeight: Dp, modifier: Modifier = Modifier, rows: Int = 6) {
  Column(modifier.fillMaxWidth().testTag("skeleton").padding(horizontal = 14.dp).semantics { }, Arrangement.spacedBy(12.dp)) {
    repeat(rows) {
      Spacer(Modifier.fillMaxWidth().height(rowHeight).clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 1f - it * .12f)))
    }
  }
}

/** Why a change was not made, in a sentence; [what] is what was tried. */
@Composable
internal fun failure(error: AppError?, what: StringKey): String = when {
  error != null && error.isServerAway -> tr(S.people_server_unreachable)
  else -> tr(what)
}
