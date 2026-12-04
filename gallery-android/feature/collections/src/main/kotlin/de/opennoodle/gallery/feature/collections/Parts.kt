package de.opennoodle.gallery.feature.collections

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.ServerListState
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.ui.design.components.Avatar
import de.opennoodle.gallery.ui.design.components.ChoiceSheet
import de.opennoodle.gallery.ui.design.components.EmptyState
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.ToastHost
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics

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

/** A page under the large title, clear of bars and keyboard; [line] says more under it, toasts show at the foot. */
@Composable
internal fun CollectionPage(
  title: String, onBack: () -> Unit, modifier: Modifier = Modifier, line: String? = null, messages: SnackbarHostState? = null,
  actions: @Composable RowScope.() -> Unit = {}, content: @Composable BoxScope.() -> Unit,
) {
  LargePage(title, onBack, modifier, actions) {
    Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).padding(top = largePageTop())) {
      if (line != null) {
        Text(
          line, Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 8.dp), MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
          overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
        )
      }
      Box(Modifier.weight(1f).fillMaxWidth(), content = content)
    }
    if (messages != null) Messages(messages, Modifier.align(Alignment.BottomCenter))
  }
}

@Composable
internal fun Messages(messages: SnackbarHostState, modifier: Modifier = Modifier) {
  ToastHost(messages, modifier.testTag("messages").imePadding().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)))
}

/** What a list leaves free below its last row. */
@Composable
internal fun bottomRoom(): Dp = WindowInsets.safeDrawing.union(WindowInsets.ime).asPaddingValues().calculateBottomPadding() + 24.dp

/** An entry of a menu. Offline, an entry that needs the server says so and does nothing. */
@Composable
internal fun MenuEntry(text: String, icon: ImageVector, tag: String, access: CollectionAccess = CollectionAccess.Allowed, onClick: () -> Unit) =
  Entry(text, icon, tag, access, false, onClick)

/** An entry that removes something: in red, last, after a divider. */
@Composable
internal fun DangerEntry(text: String, icon: ImageVector, tag: String, access: CollectionAccess = CollectionAccess.Allowed, onClick: () -> Unit) =
  Entry(text, icon, tag, access, true, onClick)

@Composable
private fun Entry(text: String, icon: ImageVector, tag: String, access: CollectionAccess, danger: Boolean, onClick: () -> Unit) {
  if (access == CollectionAccess.Hidden) return
  val enabled = access == CollectionAccess.Allowed
  val red = MaterialTheme.colorScheme.error
  DropdownMenuItem(
    { Text(text) }, onClick, Modifier.testTag(tag), leadingIcon = { Icon(icon, null) }, enabled = enabled,
    trailingIcon = if (enabled) null else ({ Text(tr(S.offline), style = MaterialTheme.typography.labelMedium) }),
    colors = if (danger) MenuDefaults.itemColors(textColor = red, leadingIconColor = red) else MenuDefaults.itemColors(),
  )
}

/** Instead of a page's content: nothing there yet, or nothing to be had, with at most one button. */
@Composable
internal fun Note(
  icon: ImageVector, title: String, text: String?, tag: String, modifier: Modifier = Modifier, action: String? = null, actionTag: String = "empty-action",
  onAction: () -> Unit = {}, actionEnabled: Boolean = true,
) = EmptyState(
  // EmptyState tags itself "empty".
  icon, title, text, (if (tag == "empty") modifier else modifier.testTag(tag)).semantics { liveRegion = LiveRegionMode.Polite }, action, actionTag, onAction, actionEnabled,
)

/** Nothing is known of it, and [error] is why. */
@Composable
internal fun MissingNote(error: AppError, failed: String, onRetry: () -> Unit, modifier: Modifier = Modifier) {
  val away = error.isServerAway
  Note(
    if (away) Icons.CloudOff else Icons.Warning, if (away) tr(S.offline) else failed, if (away) tr(S.sharing_needs_server) else null,
    if (away) "offline" else "failed", modifier, tr(S.retry), "retry", onRetry,
  )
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
      Spacer(Modifier.fillMaxWidth().height(rowHeight).clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 1f - it * .12f)))
    }
  }
}

/** Why a change was not made, in a sentence; [what] is what was tried. */
@Composable
internal fun failure(error: AppError?, what: StringKey): String = when {
  error != null && error.isServerAway -> tr(S.people_server_unreachable)
  else -> tr(what)
}

/** A row of a sheet that picks an album, a space or a folder: its picture, its name. Rows of a [de.opennoodle.gallery.ui.design.components.Group]. */
@Composable
internal fun PickRow(
  label: String, tag: String, onClick: () -> Unit, modifier: Modifier = Modifier, sub: String? = null, enabled: Boolean = true, picture: @Composable () -> Unit,
) {
  Row(
    modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(tag).clickable(enabled, role = Role.Button, onClick = onClick).alpha(if (enabled) 1f else .5f)
      .padding(start = 18.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
  ) {
    picture()
    Column(Modifier.weight(1f)) {
      Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
      if (sub != null) Text(sub, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
  }
}

/** A sort order or other choice of a list: a round button that says what is chosen, and a sheet to choose. Rows are tagged `choice:<tag>:<name>`. */
@Composable
internal fun <T : Enum<T>> ChoiceButton(
  icon: ImageVector, label: String, tag: String, selected: T, all: List<T>, words: @Composable (T) -> String, onChoose: (T) -> Unit,
  chosenWords: @Composable (T) -> String = words,
  /** What else the sheet offers under the choices, such as the size of the cards. */
  more: (@Composable ColumnScope.() -> Unit)? = null,
) {
  var isOpen by rememberSaveable { mutableStateOf(false) }
  val haptics = LocalHaptics.current
  val now = words(selected)
  RoundButton(icon, label, tag, Modifier.semantics { stateDescription = now }) { isOpen = true }
  if (isOpen) {
    val shown = all.associateWith { if (it == selected) chosenWords(it) else words(it) }
    ChoiceSheet(
      label, all, shown::getValue,
      { one ->
        isOpen = false
        haptics.play(Haptic.Tick)
        onChoose(one)
      },
      { isOpen = false }, selected = selected, tag = { "$tag:${it.name}" }, more = more,
    )
  }
}
