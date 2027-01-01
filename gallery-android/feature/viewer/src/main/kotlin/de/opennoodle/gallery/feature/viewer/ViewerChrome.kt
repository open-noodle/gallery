package de.opennoodle.gallery.feature.viewer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.ViewerAction
import de.opennoodle.gallery.core.api.ViewerButton
import de.opennoodle.gallery.core.api.ViewerOrigin
import de.opennoodle.gallery.core.api.viewerBar
import de.opennoodle.gallery.core.api.viewerMenu
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.design.components.AiStarMark
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.ToastHost
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * The bars over the photo: back, date and time, motion photo, favorite and the menu above; one line of this photo's own (video,
 * stack, a note) and the actions below. One layout for every kind of photo; what shows is the action matrix's.
 */
@Composable
internal fun ViewerChrome(
  stage: ViewerStage,
  origin: ViewerOrigin,
  photo: AssetDetails,
  stack: List<AssetDetails>,
  shown: Boolean,
  online: Boolean,
  motionPlaying: Boolean,
  player: Player,
  picture: PictureNote,
  onStack: (AssetDetails) -> Unit,
  stackShown: AssetDetails?,
  onBack: () -> Unit,
  onDetails: () -> Unit,
  onMotion: () -> Unit,
  modifier: Modifier = Modifier,
  extras: ChromeExtras? = null,
  onSlideshow: () -> Unit = {},
  onCast: () -> Unit = {},
  /** Something to say that did not come from a button here: casting a photo only this phone has. */
  told: String? = null,
  onTold: () -> Unit = {},
) {
  val scope = rememberCoroutineScope()
  val haptics = LocalHaptics.current
  val actions = stage.actions
  // The album or space the photos are of, for what its cover may be.
  val within = stage.opened?.scope
  val place by remember(actions, within) { within?.let(actions::placeOf) ?: kotlinx.coroutines.flow.flowOf(null) }.collectAsStateWithLifecycle(null)
  val context = actions.context(photo, origin, place)
  var message by remember { mutableStateOf<Message?>(null) }
  val toasts = remember { SnackbarHostState() }
  val undoLabel = tr(S.undo)
  LaunchedEffect(message) {
    val shown = message ?: return@LaunchedEffect
    val undo = shown.undo
    val result = toasts.showSnackbar(shown.text, undo?.let { undoLabel }, duration = SnackbarDuration.Short)
    if (result == SnackbarResult.ActionPerformed && undo != null) scope.launch { undo() }
    message = null
  }
  // Of this photo: when it goes meanwhile, the next one is not what was asked about.
  var confirm by remember(photo.ref.row) { mutableStateOf<ViewerAct?>(null) }
  val strings = LocalStrings.current

  LaunchedEffect(told) {
    if (told != null) {
      message = Message(told, null)
      onTold()
    }
  }

  fun run(act: ViewerAct) {
    // The slideshow and casting are the viewer's own.
    when (act) {
      ViewerAct.Menu(ViewerAction.Slideshow) -> return onSlideshow()
      ViewerAct.Menu(ViewerAction.Cast) -> return onCast()
      else -> Unit
    }
    scope.launch {
      when (val outcome = actions.act(act, photo, origin, within)) {
        ActOutcome.Done -> Unit
        is ActOutcome.Told -> message = Message(outcome.text, outcome.undo)
        is ActOutcome.Failed -> {
          haptics.play(Haptic.Reject)
          message = Message(strings.get(errorText(outcome.error)), null)
        }
      }
    }
  }

  fun ask(act: ViewerAct) {
    // Deleting for good is asked first; the trash takes it back, and has no locked photos.
    val isForGood = origin == ViewerOrigin.Trash || origin == ViewerOrigin.Locked
    if (isForGood && (act == ViewerAct.Bar(ViewerButton.Delete) || act == ViewerAct.Menu(ViewerAction.Delete))) confirm = act else run(act)
  }

  // What Spatial Scene and the moments have to say, said like the rest.
  extras?.let { more ->
    LaunchedEffect(more.spatial.said) { more.spatial.said?.let { message = Message(strings.get(it.text), null) } }
    LaunchedEffect(more.moments.said) { more.moments.said?.let { message = Message(strings.get(it.text), null) } }
  }
  Box(modifier.fillMaxSize()) {
    AnimatedVisibility(shown, enter = fadeIn(LocalMotionPolicy.current.fade()), exit = fadeOut(LocalMotionPolicy.current.fade())) {
      Box(Modifier.fillMaxSize()) {
        TopBar(stage, context, photo, origin, online, motionPlaying, onBack, onDetails, onMotion, ::ask, extras)
        Column(
          Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .background(Brush.verticalGradient(0f to Color.Transparent, .55f to OnPhoto.scrim.copy(alpha = .5f), 1f to OnPhoto.scrim.copy(alpha = .72f)))
            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)).padding(top = 26.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          if (extras != null && extras.moments.isPanel && photo.isVideo() && photo.ref.row == extras.row) {
            MomentsPanel(stage, extras.moments, extras.row, player, online)
          }
          // The line keeps its height while it changes, so that nothing below it moves.
          Box(Modifier.heightIn(min = 54.dp).fillMaxWidth(), Alignment.Center) {
            val cast by stage.casting.state.collectAsStateWithLifecycle()
            when {
              photo.isVideo() && cast.isConnected && cast.showing == photo.ref.remote -> CastControls(stage.casting, cast)
              photo.isVideo() && player.hasClip -> VideoControls(player)
              !online && photo.ref.device == null && photo.isVideo() -> Note(tr(S.viewer_video_elsewhere))
              !online && photo.ref.device == null && !picture.isExact -> Note(tr(S.viewer_full_size_elsewhere))
              // Others of a locked photo's stack are not of the folder.
              stack.size > 1 && origin != ViewerOrigin.Trash && origin != ViewerOrigin.Locked -> StackStrip(stage, stack, stackShown ?: photo, onStack)
              else -> Unit
            }
          }
          Bar(context, photo, origin, online, stage, ::ask)
        }
      }
    }
    ToastHost(toasts, Modifier.align(Alignment.BottomCenter).padding(bottom = 124.dp), onPhoto = true)
  }
  confirm?.let { act ->
    Confirm(
      tr(S.delete_dialog_title), tr(S.permanently_delete_assets_prompt, "count" to 1), tr(S.delete_permanently),
      onConfirm = {
        confirm = null
        run(act)
      },
      onDismiss = { confirm = null }, danger = true,
    )
  }
}

private class Message(val text: String, val undo: (suspend () -> AppError?)?)

@Composable
private fun TopBar(
  stage: ViewerStage,
  context: de.opennoodle.gallery.core.api.ViewerContext,
  photo: AssetDetails,
  origin: ViewerOrigin,
  online: Boolean,
  motionPlaying: Boolean,
  onBack: () -> Unit,
  onDetails: () -> Unit,
  onMotion: () -> Unit,
  act: (ViewerAct) -> Unit,
  extras: ChromeExtras?,
) {
  val actions = stage.actions
  Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(OnPhoto.scrim, Color.Transparent)))) {
    Row(
      Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(8.dp).fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      RoundButton(de.opennoodle.gallery.ui.design.components.Icons.Back, tr(S.back), "viewer-back", tint = OnPhoto.content, onClick = onBack)
      Column(Modifier.weight(1f).padding(start = 6.dp).semantics(mergeDescendants = true) { heading() }) {
        val (day, time) = whenTaken(photo)
        Text(day, color = OnPhoto.content, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(time, color = OnPhoto.content.copy(.78f), style = MaterialTheme.typography.bodySmall, maxLines = 1)
      }
      if (!online) Note(tr(S.offline), small = true)
      if (photo.isAiStarred) {
        Icon(
          de.opennoodle.gallery.ui.design.components.Icons.AiStar, tr(S.ai_star), Modifier.padding(horizontal = 8.dp).size(22.dp).testTag("viewer-ai-star"), tint = Color(AiStarMark.COLOR),
        )
      }
      // In the locked folder only the menu, and nothing while somebody else has the phone.
      val open = !context.isInLockedFolder && !context.readOnly
      if (open && photo.isMotion) {
        RoundButton(ViewerIcons.Motion, tr(if (motionPlaying) S.stop_motion_photo else S.play_motion_photo), "viewer-motion", Modifier.on(motionPlaying), tint = OnPhoto.content, onClick = onMotion)
      }
      if (open && photo.ref.remote != null && actions.mayFavorite(photo, origin)) {
        val label = tr(if (photo.isFavorite) S.unfavorite else S.favorite)
        RoundButton(if (photo.isFavorite) ViewerIcons.Favorite else ViewerIcons.FavoriteBorder, label, "viewer-favorite", tint = OnPhoto.content, enabled = online) {
          act(ViewerAct.Favorite(!photo.isFavorite))
        }
      }
      // Read-only too, as in the Flutter app, where it is no action; a locked photo has no text to show.
      if (extras != null) TextToggle(photo, extras.text)
      if (open && extras != null) ExtraButtons(stage, photo, online, extras)
      Menu(stage, context, onDetails, act, if (open && extras != null) extraEntries(photo, online, extras) else emptyList())
    }
  }
}

/** Spatial Scene and the moments of a video, beside what the action matrix has. */
internal class ChromeExtras(val row: RowKey, val spatial: SpatialState, val moments: MomentsState, val text: TextState = TextState())

/** An entry of the menu that is no action of the action matrix. */
internal class MenuExtra(val label: StringKey, val icon: ImageVector, val tag: String, val enabled: Boolean, val onClick: () -> Unit)

@Composable
private fun ExtraButtons(stage: ViewerStage, photo: AssetDetails, online: Boolean, extras: ChromeExtras) {
  val row = extras.row
  // A picture of a stack shown instead of its cover is another photo, which was not asked about.
  if (photo.ref.row != row) return
  val spatial = extras.spatial
  if (spatial.offered(row)) {
    val on = spatial.on == row
    val haptics = LocalHaptics.current
    Box(contentAlignment = Alignment.Center) {
      RoundButton(ViewerIcons.Scene, tr(if (on) S.spatial_scene_hide else S.spatial_scene_show), "viewer-spatial", Modifier.on(on), tint = OnPhoto.content) {
        haptics.play(if (on) Haptic.ToggleOff else Haptic.ToggleOn)
        spatial.toggle(row, photo) { stage.pictures.load(photo, ImagePurpose.Preview, stage.screenSide()).bitmap }
      }
      if (on && spatial.isLoading) CircularProgressIndicator(Modifier.size(40.dp).clearAndSetSemantics { }, color = OnPhoto.content, strokeWidth = 2.dp)
    }
  }
  val moments = extras.moments
  if (photo.isVideo() && moments.peopleOf(row).isNotEmpty()) {
    RoundButton(ViewerIcons.Moments, tr(S.video_person_sightings_show), "viewer-moments-button", Modifier.on(moments.isPanel), tint = OnPhoto.content) { moments.togglePanel(row) }
  }
}

/** The text the server read, over the photo (`ocr_toggle_button.widget.dart`): only a photo's, and only where it has some. */
@Composable
private fun TextToggle(photo: AssetDetails, text: TextState) {
  if (photo.isVideo() || !text.has(photo.ref.remote)) return
  val haptics = LocalHaptics.current
  RoundButton(ViewerIcons.Text, tr(if (text.on) S.hide_text_recognition else S.show_text_recognition), "viewer-text-button", Modifier.on(text.on), tint = OnPhoto.content) {
    haptics.play(if (text.on) Haptic.ToggleOff else Haptic.ToggleOn)
    text.toggle()
  }
}

/** The photo's own Spatial Scene actions, for who may edit it, as the web has them; they need the server. */
private fun extraEntries(photo: AssetDetails, online: Boolean, extras: ChromeExtras): List<MenuExtra> {
  val row = extras.row
  val spatial = extras.spatial
  val facts = spatial.facts[row]?.takeIf { spatial.isAvailable && photo.ref.row == row && it.mayChange } ?: return emptyList()
  val enabled = online && !spatial.isBusy
  return buildList {
    add(MenuExtra(S.spatial_scene_refresh_depth_map, ViewerIcons.Refresh, "menu:RefreshDepth", enabled) { spatial.act(row, photo, null, refresh = true) })
    if (facts.isOffered) add(MenuExtra(S.spatial_scene_stop_offering_photo, de.opennoodle.gallery.ui.design.components.Icons.Hide, "menu:StopOffering", enabled) { spatial.act(row, photo, false, refresh = false) })
    else add(MenuExtra(S.spatial_scene_offer_photo, ViewerIcons.Scene, "menu:Offer", enabled) { spatial.act(row, photo, true, refresh = false) })
    if (facts.choice != null) add(MenuExtra(S.spatial_scene_use_automatic, ViewerIcons.Automatic, "menu:Automatic", enabled) { spatial.act(row, photo, null, refresh = false) })
  }
}

@Composable
private fun Menu(stage: ViewerStage, context: de.opennoodle.gallery.core.api.ViewerContext, onDetails: () -> Unit, act: (ViewerAct) -> Unit, extra: List<MenuExtra>) {
  val offered = if (context.isInLockedFolder) lockedMenu(context) else viewerMenu(context)
  val entries = offered.filter { (action, _) -> action == ViewerAction.OpenInfo || stage.actions.handles(action) }
  if (entries.isEmpty() && extra.isEmpty()) return
  var open by remember { mutableStateOf(false) }
  Box {
    RoundButton(ViewerIcons.More, tr(S.more), "viewer-menu", tint = OnPhoto.content) { open = true }
    DropdownMenu(open, { open = false }, Modifier.testTag("viewer-menu-list").semantics { testTagsAsResourceId = true }) {
      // What removes comes last, in red, after a line (the design language).
      val (danger, safe) = entries.partition { (action, _) -> action in DANGER }
      @Composable
      fun entry(action: ViewerAction, disabled: de.opennoodle.gallery.core.api.DisabledReason?) = MenuRow(tr(labelOf(action)), iconOf(action), "menu:${action.name}", disabled == null, action in DANGER) {
        open = false
        if (action == ViewerAction.OpenInfo) onDetails() else act(ViewerAct.Menu(action))
      }
      for ((action, disabled) in safe) entry(action, disabled)
      for (more in extra) MenuRow(tr(more.label), more.icon, more.tag, more.enabled, false) {
        open = false
        more.onClick()
      }
      if (danger.isNotEmpty()) {
        HorizontalDivider(Modifier.testTag("viewer-menu-line"))
        for ((action, disabled) in danger) entry(action, disabled)
      }
    }
  }
}

@Composable
private fun MenuRow(text: String, icon: ImageVector, tag: String, enabled: Boolean, danger: Boolean, onClick: () -> Unit) {
  val red = MaterialTheme.colorScheme.error
  DropdownMenuItem(
    text = { Text(text) },
    onClick = onClick,
    modifier = Modifier.testTag(tag).semantics { if (danger) this[Danger] = true },
    leadingIcon = { Icon(icon, null, Modifier.testTag("menu-icon")) },
    enabled = enabled,
    colors = if (danger) MenuDefaults.itemColors(textColor = red, leadingIconColor = red) else MenuDefaults.itemColors(),
  )
}

/**
 * The menu of a locked photo, whose bar has Share alone: what iOS has there, without casting, which the server refuses for locked
 * photos, and without troubleshooting, whose page knows none. What is new in the menu does not come here by itself.
 */
private fun lockedMenu(context: de.opennoodle.gallery.core.api.ViewerContext) =
  listOf(ViewerAction.OpenInfo, ViewerAction.Slideshow, ViewerAction.RemoveFromLockedFolder, ViewerAction.Delete)
    .filter { de.opennoodle.gallery.core.api.isShown(it, context) }
    .map { it to if (context.isOnline || it == ViewerAction.OpenInfo || it == ViewerAction.Slideshow) null else de.opennoodle.gallery.core.api.DisabledReason.Offline }

/** Entries that remove the photo from somewhere. */
private val DANGER = setOf(ViewerAction.RemoveFromAlbum, ViewerAction.RemoveDeviceCopy, ViewerAction.Delete)

internal fun iconOf(action: ViewerAction): ImageVector = when (action) {
  ViewerAction.OpenInfo -> ViewerIcons.Info
  ViewerAction.LikeActivity -> ViewerIcons.Chat
  ViewerAction.Share -> ViewerIcons.Share
  ViewerAction.ShareLink -> ViewerIcons.Link
  ViewerAction.Cast -> ViewerIcons.Cast
  ViewerAction.SetAlbumCover, ViewerAction.SetSpaceCover -> ViewerIcons.Image
  ViewerAction.SetPersonPicture -> de.opennoodle.gallery.ui.design.components.Icons.Person
  ViewerAction.SimilarPhotos -> ViewerIcons.ImageSearch
  ViewerAction.SetProfilePicture -> ViewerIcons.Account
  ViewerAction.ViewInTimeline -> ViewerIcons.Calendar
  ViewerAction.Slideshow -> de.opennoodle.gallery.ui.design.components.Icons.Slideshow
  ViewerAction.Download -> ViewerIcons.Download
  ViewerAction.Upload -> ViewerIcons.Upload
  ViewerAction.OpenInBrowser -> ViewerIcons.OpenInNew
  ViewerAction.Unstack -> ViewerIcons.Unstack
  ViewerAction.Archive -> ViewerIcons.Archive
  ViewerAction.Unarchive -> ViewerIcons.Unarchive
  ViewerAction.MoveToLockedFolder -> ViewerIcons.Lock
  ViewerAction.RemoveFromLockedFolder -> ViewerIcons.LockOpen
  ViewerAction.RemoveFromAlbum -> ViewerIcons.RemoveCircle
  ViewerAction.RestoreFromTrash -> ViewerIcons.Restore
  ViewerAction.RemoveDeviceCopy -> ViewerIcons.PhoneErase
  ViewerAction.Delete -> ViewerIcons.Delete
  ViewerAction.Troubleshoot -> ViewerIcons.Bug
  ViewerAction.AddTo -> ViewerIcons.Add
}

@Composable
private fun Bar(context: de.opennoodle.gallery.core.api.ViewerContext, photo: AssetDetails, origin: ViewerOrigin, online: Boolean, stage: ViewerStage, act: (ViewerAct) -> Unit) {
  val actions = stage.actions
  val adds = actions.addEntries(context)
  val buttons = viewerBar(context, actions.mayEdit(photo)).filter { actions.handles(it) && (it != ViewerButton.Add || adds.isNotEmpty()) }
  if (buttons.isEmpty()) return
  var adding by remember { mutableStateOf(false) }
  Row(Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp).testTag("viewer-bar"), Arrangement.SpaceEvenly) {
    for (button in buttons) {
      // Without the server only what the phone has can be shared.
      val enabled = online || button == ViewerButton.Share && photo.ref.device != null
      val label = if (button == ViewerButton.Delete && origin == ViewerOrigin.Trash) S.delete_permanently else labelOf(button)
      Box {
        BarButton(iconOf(button), tr(label), "bar:${button.name}", enabled) {
          if (button == ViewerButton.Add) adding = true else act(ViewerAct.Bar(button))
        }
        if (button == ViewerButton.Add) {
          DropdownMenu(adding, { adding = false }, Modifier.testTag("viewer-add-list")) {
            for (entry in adds) DropdownMenuItem(
              text = { Text(tr(labelOf(entry))) },
              enabled = online,
              onClick = {
                adding = false
                act(ViewerAct.Menu(entry))
              },
              modifier = Modifier.testTag("add:${entry.name}"),
            )
          }
        }
      }
    }
  }
}

/** Every picture of the stack, the shown one a little larger (`asset_stack.widget.dart`). */
@Composable
private fun StackStrip(stage: ViewerStage, stack: List<AssetDetails>, shown: AssetDetails, onStack: (AssetDetails) -> Unit) {
  val haptics = LocalHaptics.current
  val policy = LocalMotionPolicy.current
  Row(
    Modifier.padding(horizontal = 10.dp).background(OnPhoto.scrim, MaterialTheme.shapes.large).padding(5.dp).horizontalScroll(rememberScrollState())
      .testTag("viewer-stack"),
    Arrangement.spacedBy(4.dp), Alignment.CenterVertically,
  ) {
    for (member in stack) {
      val isShown = member.ref.row == shown.ref.row && member.ref.remote == shown.ref.remote
      val on by animateFloatAsState(if (isShown) 1f else 0f, policy.movement(Spring.Snappy), label = "stack")
      var bitmap by remember(member.ref) { mutableStateOf<android.graphics.Bitmap?>(null) }
      LaunchedEffect(member.ref) { bitmap = orNull { stage.pictures.load(member, ImagePurpose.Cell, STRIP_SIDE).bitmap } }
      Box(
        Modifier.size(44.dp).graphicsLayer {
          val z = .86f + .14f * on
          scaleX = z
          scaleY = z
          alpha = .62f + .38f * on
        }.clip(MaterialTheme.shapes.medium).border(if (isShown) 2.dp else .5.dp, if (isShown) OnPhoto.content else Color.Gray, MaterialTheme.shapes.medium)
          .background(Color.DarkGray)
          .semantics { selected = isShown }
          .testTag("viewer-stack-member")
          .clickable(role = Role.Tab) {
            if (!isShown) haptics.play(Haptic.FastTick)
            onStack(member)
          },
      ) {
        bitmap?.let { androidx.compose.foundation.Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
      }
    }
  }
}

@Composable
internal fun Note(text: String, small: Boolean = false) {
  Row(
    Modifier.padding(end = if (small) 6.dp else 0.dp).background(OnPhoto.scrim, CircleShape).padding(start = 10.dp, end = 14.dp, top = 6.dp, bottom = 6.dp)
      .testTag("viewer-note"),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(ViewerIcons.CloudOff, null, Modifier.size(18.dp), tint = OnPhoto.content)
    Text(text, Modifier.padding(start = 7.dp), color = OnPhoto.content, style = MaterialTheme.typography.labelLarge)
  }
}

/** A [RoundButton] that is on: Spatial Scene, the moments, a motion photo playing. */
internal fun Modifier.on(on: Boolean) = semantics { if (on) selected = true }

@Composable
private fun BarButton(icon: ImageVector, label: String, tag: String, enabled: Boolean, onClick: () -> Unit) {
  Column(
    Modifier.clip(MaterialTheme.shapes.medium).clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp)
      .widthIn(min = 56.dp).testTag(tag).semantics(mergeDescendants = true) { contentDescription = label },
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    val tint = if (enabled) OnPhoto.content else OnPhoto.content.copy(.38f)
    Icon(icon, null, tint = tint)
    Text(label, color = tint, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}

/** The day and the time it was taken, as where it was taken; else in this phone's zone. */
@Composable
private fun whenTaken(photo: AssetDetails): Pair<String, String> {
  val locale = LocalStrings.current.locale.locale
  return remember(photo.localDateTime, photo.createdAt, locale) { takenAt(photo, locale) }
}

internal fun takenAt(photo: AssetDetails, locale: java.util.Locale): Pair<String, String> {
  val at = photo.localDateTime?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC) } ?: Instant.ofEpochMilli(photo.createdAt).atZone(ZoneId.systemDefault())
  return DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(at) to
    DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).format(at)
}

/** Both, as one sentence for TalkBack. */
internal fun dayAndTime(photo: AssetDetails, locale: java.util.Locale): String = takenAt(photo, locale).let { (day, time) -> "$day, $time" }

internal fun labelOf(action: ViewerAction): StringKey = when (action) {
  ViewerAction.OpenInfo -> S.info
  ViewerAction.LikeActivity -> S.activity
  ViewerAction.Share -> S.share
  ViewerAction.ShareLink -> S.share_link
  ViewerAction.Cast -> S.cast
  ViewerAction.SetAlbumCover -> S.set_as_album_cover
  ViewerAction.SetSpaceCover -> S.set_as_space_cover
  ViewerAction.SetPersonPicture -> S.set_as_featured_photo
  ViewerAction.SimilarPhotos -> S.search_mode_similar_to
  ViewerAction.SetProfilePicture -> S.set_as_profile_picture
  ViewerAction.ViewInTimeline -> S.view_in_timeline
  ViewerAction.Slideshow -> S.slideshow
  ViewerAction.Download -> S.download
  ViewerAction.Upload -> S.upload
  ViewerAction.OpenInBrowser -> S.open_in_browser
  ViewerAction.Unstack -> S.unstack
  ViewerAction.Archive -> S.to_archive
  ViewerAction.Unarchive -> S.unarchive
  ViewerAction.MoveToLockedFolder -> S.move_to_locked_folder
  ViewerAction.RemoveFromLockedFolder -> S.remove_from_locked_folder
  ViewerAction.RemoveFromAlbum -> S.remove_from_album
  ViewerAction.RestoreFromTrash -> S.restore
  ViewerAction.RemoveDeviceCopy -> S.control_bottom_app_bar_delete_from_local
  ViewerAction.Delete -> S.delete
  ViewerAction.Troubleshoot -> S.troubleshoot
  ViewerAction.AddTo -> S.add_to_album_or_space
}

private fun labelOf(button: ViewerButton): StringKey = when (button) {
  ViewerButton.Restore -> S.restore
  ViewerButton.Share -> S.share
  ViewerButton.Upload -> S.upload
  ViewerButton.Edit -> S.edit
  ViewerButton.Add -> S.add
  ViewerButton.Delete -> S.delete
}

private fun iconOf(button: ViewerButton): ImageVector = when (button) {
  ViewerButton.Restore -> ViewerIcons.Restore
  ViewerButton.Share -> ViewerIcons.Share
  ViewerButton.Upload -> ViewerIcons.Upload
  ViewerButton.Edit -> ViewerIcons.Edit
  ViewerButton.Add -> ViewerIcons.Add
  ViewerButton.Delete -> ViewerIcons.Delete
}

internal fun errorText(error: AppError): StringKey = when (error) {
  AppError.Offline, AppError.Unreachable -> S.offline
  else -> S.error_title
}

private const val STRIP_SIDE = 132

/** A menu entry that removes something, drawn in red. */
internal val Danger = androidx.compose.ui.semantics.SemanticsPropertyKey<Boolean>("Danger")
