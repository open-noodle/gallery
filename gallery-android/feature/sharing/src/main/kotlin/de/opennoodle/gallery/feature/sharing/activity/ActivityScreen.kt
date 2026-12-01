package de.opennoodle.gallery.feature.sharing.activity

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.AlbumDetails
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.CollectionContext
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.DisabledReason
import de.opennoodle.gallery.core.api.activityAccess
import de.opennoodle.gallery.core.api.mayRemoveActivity
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.activity.Activities
import de.opennoodle.gallery.core.rest.activity.Activity
import de.opennoodle.gallery.core.rest.activity.ActivityType
import de.opennoodle.gallery.core.rest.activity.likeOf
import de.opennoodle.gallery.feature.sharing.Content
import de.opennoodle.gallery.feature.sharing.LastKnown
import de.opennoodle.gallery.feature.sharing.MissingNote
import de.opennoodle.gallery.feature.sharing.Note
import de.opennoodle.gallery.feature.sharing.RoundButton
import de.opennoodle.gallery.feature.sharing.SharingIcons
import de.opennoodle.gallery.feature.sharing.SharingPage
import de.opennoodle.gallery.feature.sharing.SharingPictures
import de.opennoodle.gallery.feature.sharing.SkeletonRows
import de.opennoodle.gallery.feature.sharing.SwipeToAsk
import de.opennoodle.gallery.feature.sharing.Thumbnail
import de.opennoodle.gallery.feature.sharing.UserAvatar
import de.opennoodle.gallery.feature.sharing.ago
import de.opennoodle.gallery.feature.sharing.content
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** What the page asks of the app. */
class ActivityHooks(
  /** Null where there is no name to be had. */
  val nameOf: suspend (RemoteId) -> String?,
  /** Null: there is no viewer yet. */
  val openPhoto: ((RemoteId) -> Unit)? = null,
  /** A whole stream has come, so an album that is not here is nowhere. */
  val isWhole: Boolean = false,
)

/** What was said and liked about [albumId], or about one photo in it. */
@Composable
fun ActivityScreen(
  albumId: RemoteId, asset: RemoteId?, collections: CollectionsPort, activities: Activities, context: CollectionContext, pictures: SharingPictures, hooks: ActivityHooks,
  onBack: () -> Unit, modifier: Modifier = Modifier,
) {
  // Null until it was looked for.
  val found by remember(collections, albumId) { collections.album(albumId).map { listOfNotNull(it) } }.collectAsStateWithLifecycle(null as List<AlbumDetails>?)
  val list = remember(activities, albumId, asset) { activities.of(albumId, asset) }
  val state by list.state.collectAsStateWithLifecycle()
  val name by produceState<String?>(null, asset, hooks) { value = asset?.let { hooks.nameOf(it) } }
  val messages = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()
  val strings = LocalStrings.current
  val haptics = LocalHaptics.current
  var removing by rememberSaveable { mutableStateOf<String?>(null) }
  var liking by remember { mutableStateOf(false) }
  val album = found?.firstOrNull()?.album
  val content = state.content(context.isOnline)
  val shown = (content as? Content.Shown)?.value
  fun fail(text: StringKey) {
    haptics.play(Haptic.Reject)
    scope.launch {
      messages.currentSnackbarData?.dismiss()
      messages.showSnackbar(strings.get(text))
    }
  }
  val access = album?.let { activityAccess(it, context) } ?: CollectionAccess.Hidden
  SharingPage(
    album?.name ?: tr(S.activity), onBack, modifier, line = name ?: if (asset != null) tr(S.activity) else null,
    actions = {
      if (album != null && access != CollectionAccess.Hidden) {
        val liked = shown?.likeOf(context.viewer, asset)
        LikeButton(liked != null, access == CollectionAccess.Allowed && shown != null && !liking) {
          liking = true
          scope.launch {
            val error = (if (liked != null) activities.remove(liked) else activities.like(albumId, asset)).await()
            liking = false
            if (error == null) haptics.play(if (liked != null) Haptic.ToggleOff else Haptic.ToggleOn)
            else fail(if (liked != null) S.errors_unable_to_remove_reaction else S.activity_like_failed)
          }
        }
      }
    },
  ) {
    if (album == null && found != null && hooks.isWhole) {
      Note(SharingIcons.Chat, tr(S.activity_album_gone), null, "gone")
      return@SharingPage
    }
    Column(Modifier.fillMaxSize()) {
      (content as? Content.Shown)?.staleSince?.let { LastKnown(it) }
      Box(Modifier.weight(1f).fillMaxWidth()) {
        when (content) {
          Content.Loading -> SkeletonRows(64.dp)
          is Content.Missing -> MissingNote(content.error, S.spaces_error_loading_activities, { scope.launch { list.refresh() } })
          is Content.Shown ->
            if (content.value.isEmpty()) Note(SharingIcons.Chat, tr(S.activity_empty), tr(S.activity_empty_description), "empty")
            else Conversation(content.value, asset == null, context.viewer, pictures, hooks.openPhoto, { album != null && mayRemoveActivity(it.user?.id, album, context) }) { removing = "${it.id}" }
        }
        // Above the box: what was refused is there to be sent again.
        SnackbarHost(messages, Modifier.align(Alignment.BottomCenter))
      }
      if (album != null && access != CollectionAccess.Hidden) CommentBox(access, album) { text -> activities.comment(albumId, asset, text).await().also { if (it != null) fail(S.errors_unable_to_add_comment) } == null }
    }
  }
  val leaving = removing?.let { id -> shown?.firstOrNull { "${it.id}" == id } }
  if (leaving != null) Confirm(
    tr(S.shared_album_activity_remove_title), tr(S.shared_album_activity_remove_content), tr(S.delete),
    {
      removing = null
      scope.launch { if (activities.remove(leaving).await() == null) haptics.play(Haptic.Confirm) else fail(S.errors_unable_to_remove_reaction) }
    },
    { removing = null },
  )
}

/** Pops once the server has taken it. */
@Composable
private fun LikeButton(liked: Boolean, enabled: Boolean, onClick: () -> Unit) {
  val policy = LocalMotionPolicy.current
  val pop = remember { Animatable(1f) }
  var before by remember { mutableStateOf(liked) }
  LaunchedEffect(liked) {
    if (liked && !before) {
      pop.snapTo(if (policy.reduced) 1f else 1.3f)
      pop.animateTo(1f, policy.movement(Spring.Bouncy))
    }
    before = liked
  }
  RoundButton(
    if (liked) SharingIcons.Like else SharingIcons.LikeOutline, tr(S.like), "like",
    Modifier.semantics { selected = liked }.graphicsLayer {
      scaleX = pop.value
      scaleY = pop.value
    },
    enabled, if (liked) MaterialTheme.colorScheme.primary else Color.Unspecified, onClick,
  )
}

/** The newest at the bottom, where the hand is. */
@Composable
private fun Conversation(
  all: List<Activity>, ofAlbum: Boolean, viewer: RemoteId?, pictures: SharingPictures, openPhoto: ((RemoteId) -> Unit)?, mayRemove: (Activity) -> Boolean, onRemove: (Activity) -> Unit,
) {
  val list = rememberLazyListState()
  val policy = LocalMotionPolicy.current
  val newest = all.last()
  var before by remember { mutableStateOf(newest.id) }
  LaunchedEffect(newest.id) {
    // What others say does not take the page away from who reads above.
    if (newest.id != before && (newest.user?.id == viewer || list.firstVisibleItemIndex <= 1)) if (policy.reduced) list.scrollToItem(0) else list.animateScrollToItem(0)
    before = newest.id
  }
  LazyColumn(
    Modifier.fillMaxSize().testTag("activities"), list, PaddingValues(horizontal = 14.dp, vertical = 10.dp), reverseLayout = true, verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.Bottom),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    items(all.asReversed(), key = { "${it.id}" }) { one ->
      Entry(one, ofAlbum, one.user?.id == viewer && viewer != null, pictures, openPhoto, mayRemove(one), { onRemove(one) }, Modifier.animateItem(policy.fade(), policy.movement(Spring.Gentle), policy.fade()))
    }
  }
}

@Composable
private fun Entry(
  one: Activity, ofAlbum: Boolean, isOwn: Boolean, pictures: SharingPictures, openPhoto: ((RemoteId) -> Unit)?, mayRemove: Boolean, onRemove: () -> Unit, modifier: Modifier,
) {
  SwipeToAsk(mayRemove, RoundedCornerShape(20.dp), .7f, true, onRemove, modifier.widthIn(max = 720.dp)) {
    Bubble(one, ofAlbum, isOwn, pictures, openPhoto, if (mayRemove) onRemove else null)
  }
}

@Composable
private fun Bubble(one: Activity, ofAlbum: Boolean, isOwn: Boolean, pictures: SharingPictures, openPhoto: ((RemoteId) -> Unit)?, onRemove: (() -> Unit)?) {
  val colors = MaterialTheme.colorScheme
  val haptics = LocalHaptics.current
  val who = one.user?.name.orEmpty()
  val time = ago(one.createdAt)
  val photo = one.asset?.takeIf { ofAlbum }
  val liked = tr(S.user_liked, "user" to who, "type" to if (one.asset != null) "image" else "other")
  val said = if (one.type == ActivityType.Like) "$liked, $time" else "$who: ${one.text}, $time"
  val delete = tr(S.delete)
  val view = tr(S.view)
  BoxWithConstraints(
    Modifier.fillMaxWidth().background(colors.surface).testTag("activity:${one.id}")
      .then(
        if (onRemove == null) Modifier else Modifier.combinedClickable(onLongClickLabel = delete, onLongClick = {
          haptics.play(Haptic.LongPress)
          onRemove()
        }) { },
      )
      .semantics(mergeDescendants = true) {
        contentDescription = said
        // A tap does nothing.
        if (onRemove != null) onClick(null, null)
        customActions = listOfNotNull(
          onRemove?.let { remove -> CustomAccessibilityAction(delete) { remove(); true } },
          photo?.let { id -> openPhoto?.let { open -> CustomAccessibilityAction(view) { open(id); true } } },
        )
      },
  ) {
    val most = maxWidth * .72f
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), if (isOwn) Arrangement.End else Arrangement.Start) {
      if (!isOwn) {
        val user = one.user
        if (user != null) UserAvatar(user.id, user.name, user.avatarColor, user.hasPicture, user.pictureChangedAt, pictures, 32.dp, Modifier.padding(top = 2.dp)) else Spacer(Modifier.size(32.dp))
        Spacer(Modifier.size(10.dp))
      }
      Column(horizontalAlignment = if (isOwn) Alignment.End else Alignment.Start, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (photo != null) Box {
          Thumbnail(
            photo, pictures, RoundedCornerShape(16.dp),
            // A screen reader has it as an action of the whole.
            Modifier.size(132.dp).clearAndSetSemantics { testTag = "photo:${one.id}" }.then(if (openPhoto != null) Modifier.clickable { openPhoto(photo) } else Modifier),
          )
          if (one.type == ActivityType.Like) LikeMark(Modifier.align(Alignment.BottomEnd).padding(6.dp))
        } else if (one.type == ActivityType.Like) {
          LikeMark()
        }
        if (one.text.isNotEmpty()) Surface(
          Modifier.widthIn(max = most), RoundedCornerShape(20.dp), if (isOwn) colors.primaryContainer else colors.surfaceContainerHigh,
        ) { Text(one.text, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), style = MaterialTheme.typography.bodyLarge) }
        Text("${apart(who)} • ${apart(time)}", Modifier.widthIn(max = most), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
      }
    }
  }
}

/** Whatever the direction of [text], it does not mix with what it stands beside. */
private fun apart(text: String) = "\u2068$text\u2069"

@Composable
private fun LikeMark(modifier: Modifier = Modifier) {
  Box(modifier.size(34.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape), Alignment.Center) {
    Icon(SharingIcons.Like, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
  }
}

/** What is typed stays until the server has it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CommentBox(access: CollectionAccess, album: Album, onSend: suspend (String) -> Boolean) {
  var text by rememberSaveable(album.id.toString()) { mutableStateOf("") }
  var sending by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  val focus = LocalFocusManager.current
  val enabled = access == CollectionAccess.Allowed
  val send = {
    val said = text
    if (said.isNotBlank() && !sending && enabled) {
      sending = true
      scope.launch {
        if (onSend(said)) {
          // Not what was typed meanwhile.
          if (text == said) text = ""
          focus.clearFocus()
        }
        sending = false
      }
    }
    Unit
  }
  val hint = when (access) {
    CollectionAccess.Disabled(DisabledReason.TurnedOff) -> tr(S.shared_album_activities_input_disable)
    CollectionAccess.Allowed -> tr(S.say_something)
    else -> tr(S.sharing_changes_need_server)
  }
  val colors = MaterialTheme.colorScheme
  Column(
    Modifier.fillMaxWidth().background(colors.surface).windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets.ime).only(WindowInsetsSides.Bottom)),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    HorizontalDivider(color = colors.outlineVariant)
    Row(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
      TextField(
        text, { text = it }, Modifier.weight(1f).heightIn(min = 52.dp).testTag("comment"), enabled, placeholder = { Text(hint) }, maxLines = 5, shape = RoundedCornerShape(26.dp),
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { send() }),
        colors = TextFieldDefaults.colors(
          focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, disabledIndicatorColor = Color.Transparent,
          focusedContainerColor = colors.surfaceContainerHigh, unfocusedContainerColor = colors.surfaceContainerHigh, disabledContainerColor = colors.surfaceContainerLow,
        ),
      )
      RoundButton(SharingIcons.Send, tr(S.send_message), "send", Modifier, enabled && text.isNotBlank() && !sending, colors.primary, send)
    }
  }
}
