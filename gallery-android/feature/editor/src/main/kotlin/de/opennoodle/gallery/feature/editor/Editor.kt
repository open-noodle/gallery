package de.opennoodle.gallery.feature.editor

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min as minOf
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.model.isServerAway
import de.opennoodle.gallery.core.rest.editor.Adjust
import de.opennoodle.gallery.core.rest.editor.AppliedLook
import de.opennoodle.gallery.core.rest.editor.CropBox
import de.opennoodle.gallery.core.rest.editor.CropFrame
import de.opennoodle.gallery.core.rest.editor.CropGuideChoice
import de.opennoodle.gallery.core.rest.editor.DepthMap
import de.opennoodle.gallery.core.rest.editor.EditDraft
import de.opennoodle.gallery.core.rest.editor.EditorState
import de.opennoodle.gallery.core.rest.editor.Loupe
import de.opennoodle.gallery.core.rest.editor.PhotoSize
import de.opennoodle.gallery.core.rest.editor.Straighten
import de.opennoodle.gallery.core.rest.editor.autoAdjust
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.EmptyState
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.Notice
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.ToastHost
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.LocalBackDepth
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Over everything, above the viewer: back reaches it first. While it [onCovers], nothing beneath is drawn. */
@Composable
fun EditorOverlay(stage: EditorStage, onCovers: (Boolean) -> Unit, modifier: Modifier = Modifier) {
  val open = stage.opened
  if (open == null) {
    LaunchedEffect(Unit) { onCovers(false) }
    stage.added?.let { Added(tr(it), { stage.added = null }, modifier) }
    return
  }
  LaunchedEffect(open) { onCovers(true) }
  key(open) {
    CompositionLocalProvider(LocalBackDepth provides LocalBackDepth.current + 1) {
      EditorScreen(open, stage, modifier)
    }
  }
}


/** Where the edited photo went, over what is beneath: it is not the one that was opened. */
@Composable
private fun Added(text: String, onSaid: () -> Unit, modifier: Modifier) {
  val toasts = remember { SnackbarHostState() }
  LaunchedEffect(toasts) {
    toasts.showSnackbar(text)
    onSaid()
  }
  Box(modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = 72.dp), Alignment.BottomCenter) { ToastHost(toasts, onPhoto = true) }
}

/** The editor's own look: dark, as photo editors are, in the app's accent. */
@Composable
private fun EditorTheme(content: @Composable () -> Unit) {
  val accent = MaterialTheme.colorScheme.let { if (it.background.luminance() < .5f) it.primary else it.inversePrimary }
  val scheme = remember(accent) { darkColorScheme(primary = accent, background = Color.Black, surface = Color.Black) }
  MaterialTheme(scheme, MaterialTheme.shapes, MaterialTheme.typography) {
    CompositionLocalProvider(LocalContentColor provides OnPhoto.content, content = content)
  }
}

private fun Color.luminance() = .2126f * red + .7152f * green + .0722f * blue

@Composable
internal fun EditorScreen(open: OpenEdit, stage: EditorStage, modifier: Modifier = Modifier) {
  val state by open.session.state.collectAsState()
  val reachable by stage.ports.online.collectAsState()
  // On this phone no server is needed.
  val online = reachable || open.here != null
  val scope = rememberCoroutineScope()
  val haptics = LocalHaptics.current
  var asking by remember { mutableStateOf(false) }
  val drawing = LocalDrawing.current
  val drawer = remember(drawing) { markupDrawer(drawing) }

  val ready = state as? EditorState.Ready
  fun leave() {
    if (ready != null && ready.hasChanges && !ready.saving) asking = true else stage.close()
  }
  OnBack(BackLayer.Page) { leave() }

  // The app may not have noticed that the server is away, and the photo is here too.
  val standIn = open.fallback?.takeIf { (state as? EditorState.Failed)?.error?.isServerAway == true }
  LaunchedEffect(standIn) { if (standIn != null) stage.open(standIn) }

  LaunchedEffect(state) {
    val done = state
    if (done == EditorState.Saved || done is EditorState.Copied) {
      haptics.play(Haptic.Confirm)
      open.photo?.let(stage.ports::saved)
      stage.close()
      stage.added = when {
        done is EditorState.Copied -> if (done.stacked) S.editor_save_copy_stacked else S.editor_save_copy_success
        open.here != null -> S.editor_device_saved
        else -> null
      }
    }
  }
  // The server came back: an editor that could not open tries again.
  LaunchedEffect(online) { if (online && state is EditorState.Failed) open.session.load() }

  EditorTheme {
    BoxWithConstraints(modifier.fillMaxSize().background(Color.Black).windowInsetsPadding(WindowInsets.safeDrawing).testTag("editor")) {
      val wide = maxWidth > maxHeight && maxWidth >= 600.dp
      Column(Modifier.fillMaxSize()) {
        TopBar(
          ready = ready,
          online = online,
          onClose = ::leave,
          onUndo = {
            open.desk.finish()
            open.session.undo()
          },
          onRedo = {
            open.desk.finish()
            open.session.redo()
          },
          onSave = {
            scope.launch {
              open.desk.finish()
              if (open.session.save(drawer) != null) haptics.play(Haptic.Reject)
            }
          },
          onCopy = {
            scope.launch {
              open.desk.finish()
              if (open.session.saveCopy(drawer) != null) haptics.play(Haptic.Reject)
            }
          },
          onReset = {
            open.straightened = null
            open.showsDepth = false
            ready?.draft?.trim?.let { open.session.change(ready.draft.copy(trim = it.whole())) } ?: open.session.reset()
          },
        )
        when (val now = state) {
          EditorState.Loading, EditorState.Saved, is EditorState.Copied -> Box(Modifier.fillMaxSize())
          is EditorState.Failed -> if (standIn != null) Box(Modifier.fillMaxSize()) else Failure(
            now.error, mayRetry = if (open.here == null) now.error.isServerAway || now.error == AppError.Unreachable else now.error != AppError.Unsupported,
            onRetry = open.session::load,
          )
          // One height for every tool, so that the photo stays where it is; what does not fit scrolls, or the panel is pulled up.
          is EditorState.Ready -> {
            val height = this@BoxWithConstraints.maxHeight
            Ready(open, now, online, wide, minOf(300.dp, (height - 56.dp) * .5f), height * PULLED_UP, stage.ports)
          }
        }
      }
    }
    if (asking) {
      Confirm(
        tr(S.editor_discard_edits_title), tr(S.editor_discard_edits_prompt), tr(S.editor_discard_edits_confirm),
        onConfirm = {
          asking = false
          stage.close()
        },
        onDismiss = { asking = false },
        danger = true,
      )
    }
  }
}

/** The editor's chrome over the photo: close at the start, as it discards, and the main action at the end. */
@Composable
private fun TopBar(
  ready: EditorState.Ready?, online: Boolean, onClose: () -> Unit, onUndo: () -> Unit, onRedo: () -> Unit, onSave: () -> Unit, onCopy: () -> Unit,
  onReset: () -> Unit,
) {
  Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 6.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
    Arrangement.spacedBy(4.dp), Alignment.CenterVertically,
  ) {
    RoundButton(Icons.Close, tr(S.close), "editor-close", tint = OnPhoto.content, onClick = onClose)
    // Beside the buttons there may be no room for it, and its first letter alone says nothing.
    var fits by remember { mutableStateOf(true) }
    Text(
      tr(S.edit), Modifier.weight(1f).padding(start = 4.dp).alpha(if (fits) 1f else 0f).semantics { heading() },
      style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, onTextLayout = { fits = !it.hasVisualOverflow },
    )
    val idle = ready != null && !ready.saving
    RoundButton(EditorIcons.Undo, tr(S.undo), "undo", tint = OnPhoto.content, enabled = idle && ready.history.canUndo, onClick = onUndo)
    RoundButton(EditorIcons.Redo, tr(S.redo), "redo", tint = OnPhoto.content, enabled = idle && ready.history.canRedo, onClick = onRedo)
    if (ready != null) MoreMenu(ready, idle, online, onCopy, onReset)
    // Saving says so on the button itself: no spinner over the photo.
    MainButton(
      tr(S.save), onSave, Modifier.padding(start = 4.dp).testTag("save"), enabled = idle && online && ready.hasChanges, busy = ready?.saving == true, fill = false,
    )
  }
}

/** Another way to save, and back to the photo as it was taken, which undo takes back. */
@Composable
private fun MoreMenu(ready: EditorState.Ready, enabled: Boolean, online: Boolean, onCopy: () -> Unit, onReset: () -> Unit) {
  var open by remember { mutableStateOf(false) }
  val trim = ready.draft.trim
  Box {
    RoundButton(EditorIcons.More, tr(S.more), "more", tint = OnPhoto.content, enabled = enabled) { open = true }
    DropdownMenu(open, { open = false }) {
      if (ready.offersCopy) {
        DropdownMenuItem({ Text(tr(S.editor_save_copy)) }, { open = false; onCopy() }, Modifier.testTag("save-copy"), enabled = online && ready.canCopy)
      }
      val red = MaterialTheme.colorScheme.error
      DropdownMenuItem(
        { Text(tr(if (trim != null) S.editor_trim_reset_to_full_duration else S.editor_reset_all_changes)) }, { open = false; onReset() }, Modifier.testTag("reset"),
        leadingIcon = { Icon(EditorIcons.Reset, null) }, enabled = if (trim != null) !trim.isWhole else ready.canReset,
        colors = MenuDefaults.itemColors(textColor = red, leadingIconColor = red),
      )
    }
  }
}

@Composable
private fun Failure(error: AppError, mayRetry: Boolean, onRetry: () -> Unit) {
  // Closed from the bar above, as always.
  EmptyState(
    Icons.Warning,
    when {
      error.isServerAway -> tr(S.editor_needs_server)
      error is AppError.Validation && !error.message.isNullOrBlank() -> ServerText.line(error.message)
      else -> tr(S.editor_edits_applied_error)
    },
    null,
    Modifier.testTag("editor-problem").semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    action = if (mayRetry) tr(S.retry) else null, actionTag = "retry", onAction = onRetry,
  )
}

@Composable
private fun Ready(open: OpenEdit, ready: EditorState.Ready, online: Boolean, wide: Boolean, panelHeight: Dp, tallHeight: Dp, ports: EditorPorts) {
  // A photo that has a portrait keeps its tool, also where no new depth maps are made.
  val hasPortrait = ready.original.adjust.portrait.isActive
  val tools = EditorTool.of(ready.tools, ready.support, ports.makesDepth || hasPortrait, ready.canDraw)
  val tool = open.tool?.takeIf { it in tools } ?: tools.first()
  val scope = rememberCoroutineScope()
  val haptics = LocalHaptics.current
  var guide by remember { mutableStateOf(ports.cropGuide) }
  val enabled = !ready.saving
  val drawing = LocalDrawing.current
  // A saved blur shows at once, before anyone looks at its tool.
  LaunchedEffect(open, tool == EditorTool.Portrait || ready.draft.adjust.portrait.isActive) {
    if (EditorTool.Portrait in tools && (tool == EditorTool.Portrait || ready.draft.adjust.portrait.isActive)) open.loadDepth(ports, drawing)
  }
  // Something to know first, or what went wrong.
  val whole = open.here?.let { here ->
    listOfNotNull(tr(if (here.isOnServer) S.editor_device_offline_note else S.editor_device_only_note), if (here.isMotion) tr(S.editor_device_still_note) else null).joinToString(" ")
  }
  val (notice, failed) = when {
    !online -> tr(S.editor_offline_kept) to false
    ready.error != null -> ready.error!!.let {
      if (it.isServerAway) tr(S.editor_offline_kept) to false
      else if (it == AppError.DeviceFull) tr(S.download_no_space) to true
      else (if (it is AppError.Validation && !it.message.isNullOrBlank()) ServerText.line(it.message) else tr(if (ready.copyFailed) S.editor_save_copy_error else S.editor_edits_applied_error)) to true
    }
    ready.transformsLocked && tool == EditorTool.Crop -> tr(S.editor_newer_edits) to false
    else -> null to false
  }
  var position by remember { mutableLongStateOf(ready.draft.trim?.startMs ?: 0) }
  val clip = remember(open) { if (ready.tools.trim) open.photo?.let(ports::clip) else null }
  var playing by remember { mutableStateOf(false) }

  val preview: @Composable (Modifier) -> Unit = { modifier ->
    if (tool == EditorTool.Trim) {
      TrimPreview(clip, ready.draft.trim!!, playing, { position = it }, { playing = false }, modifier)
    } else {
      PhotoPreview(
        open, ready, tool == EditorTool.Crop && !ready.transformsLocked && enabled, guide, ports, modifier, hasPortrait = EditorTool.Portrait in tools,
        isWhole = tool == EditorTool.Crop,
        pad = if (tool != EditorTool.Markup) null else { place ->
          MarkupPad(open.desk, open.desk.draft, place, enabled)
          MarkupBar(open.desk, open.desk.draft, place, enabled)
        },
        onTap = open.depthReady?.takeIf { tool == EditorTool.Portrait && enabled }?.let { depth ->
          { x, y, size ->
            open.showsDepth = false
            open.tapped = Tapped(x, y)
            open.session.change(ready.draft.focused(x.toDouble(), y.toDouble(), size, depth.map, depth.aim))
            haptics.play(Haptic.Tick)
          }
        },
      )
    }
  }
  val signing = tool == EditorTool.Markup && open.desk.draft.isSigning
  // The keyboard leaves room for the words only.
  val typing = tool == EditorTool.Markup && WindowInsets.ime.getBottom(LocalDensity.current) > 0
  val tabs: @Composable () -> Unit = {
    // A finger that signs needs the room too.
    if (tools.size > 1 && !signing && !typing) ToolTabs(tools, tool) {
        if (tool == EditorTool.Markup && it != tool) open.desk.leave()
        open.tool = it
        open.showsDepth = false
      }
  }
  val panel: @Composable () -> Unit = {
    Column(Modifier.fillMaxWidth()) {
      if (notice != null && !typing) {
        val place = Modifier.padding(horizontal = 20.dp, vertical = 8.dp).testTag("editor-notice")
        if (failed) Problem(notice, place) else Notice(notice, place, warning = false)
      } else if (whole != null && !typing && !open.hidesNote) {
        ShortNote(tr(S.editor_device_short_note), whole, { open.hidesNote = true }, Modifier.padding(horizontal = 20.dp).testTag("editor-notice"))
      }
      val draft = ready.draft
      val session = open.session
      val auto = {
        open.samples?.let {
          session.change(draft.coloured(autoAdjust(it.small.pixels, draft.adjust.invert)))
          haptics.play(Haptic.Tick)
        }
        Unit
      }
      when (tool) {
        EditorTool.Looks -> LooksPanel(
          draft, open.samples, enabled, onMove = { session.move(draft.looking(it)) }, onSettle = session::settle,
          onPick = { look -> session.change(draft.looking(look?.let { AppliedLook(it) })) }, onAuto = auto,
        )
        EditorTool.Crop -> { val crops = enabled && !ready.transformsLocked && ready.size != null; CropPanel(
          draft.ratio, crops,
          onTurn = { session.change(draft.turned(it)) },
          onFlipHorizontally = { session.change(draft.flippedHorizontally()) },
          onFlipVertically = { session.change(draft.flippedVertically()) },
          onRatio = { ratio ->
            val frame = ready.size?.let { CropFrame(it, draft.transform.orientation, draft.transform.crop, draft.ratio).shaped(ratio) }
            session.change(draft.copy(ratio = ratio, transform = draft.transform.copy(crop = frame?.crop ?: draft.transform.crop)))
          },
        )
        LevelPanel(
          draft.shownDegrees.takeIf { ready.support.straighten }, open.straightened, guide, crops,
          onMove = {
            open.straightened = null
            open.straightening = true
            session.move(draft.straightened(it))
          },
          onSettle = {
            open.straightening = false
            session.settle()
          },
          onStraighten = {
            open.samples?.let { samples ->
              scope.launch {
                val found = withContext(Dispatchers.Default) { samples.findStraight() }
                open.straightened = when {
                  found == null -> Straightened.Unclear
                  abs(found) < Straighten.STRAIGHT -> Straightened.Already
                  else -> null
                }
                val now = (session.state.value as? EditorState.Ready)?.draft
                if (found != null && now != null) session.change(now.copy(adjust = now.adjust.copy(straighten = if (open.straightened == null) found else 0.0)))
                haptics.play(Haptic.Tick)
              }
            }
          },
          onGuide = {
            guide = it
            ports.cropGuide = it
          },
        ) }
        EditorTool.Adjust -> AdjustPanel(
          draft.adjust, ready.support, enabled, open.samples != null, onMove = { session.move(draft.coloured(it)) }, onSettle = session::settle,
          onChange = { to ->
            // A negative keeps its look, which is drawn on the positive.
            session.change(if (to.invert != draft.adjust.invert) draft.copy(adjust = to) else draft.coloured(to))
          },
          onAuto = auto,
        )
        EditorTool.Portrait -> PortraitPanel(
          draft.adjust.portrait, open.depth, open.samples, open.showsDepth, enabled, onRetry = { open.loadDepth(ports, drawing) },
          onMove = { change ->
            open.showsDepth = false
            session.move(draft.portrayed(open.depthReady?.aim, change))
          },
          onSettle = session::settle,
          onLight = { light ->
            open.showsDepth = false
            session.change(draft.portrayed(open.depthReady?.aim) { it.lit(light) })
          },
          onShowDepth = { open.showsDepth = !open.showsDepth },
        )
        EditorTool.Markup -> MarkupPanel(open.desk, open.desk.draft, ports, enabled, typing, if (wide) 400.dp else panelHeight)
        EditorTool.Trim -> { val trim = draft.trim!!; TrimPanel(
          trim, position, playing, enabled,
          onMove = { session.move(draft.copy(trim = it)) },
          onSettle = session::settle,
          onSeek = { clip?.seek(it); position = it },
          onPlay = {
            val c = clip ?: return@TrimPanel
            if (!c.isPlaying && (c.position < trim.startMs || c.position >= trim.endMs)) c.seek(trim.startMs)
            c.play(!c.isPlaying)
            playing = c.isPlaying
          },
        ) }
      }
    }
  }

  val scroll = rememberScrollState()
  // Something went wrong while it was scrolled away.
  LaunchedEffect(notice) { if (notice != null) scroll.animateScrollTo(0) }
  if (wide) {
    Row(Modifier.fillMaxSize()) {
      preview(Modifier.weight(1f).fillMaxHeight())
      Column(Modifier.width(380.dp).fillMaxHeight()) {
        tabs()
        Column(Modifier.weight(1f).verticalScroll(scroll)) { panel() }
      }
    }
  } else {
    val pull = rememberPanelPull(panelHeight, tallHeight)
    val canPull = enabled && tool != EditorTool.Trim && !typing && !signing
    Column(Modifier.fillMaxSize()) {
      preview(Modifier.weight(1f).fillMaxWidth())
      // A video has one tool, and typing takes what it needs.
      val height = when {
        tool == EditorTool.Trim || typing -> Modifier.heightIn(max = panelHeight)
        signing -> Modifier.height(panelHeight)
        else -> Modifier.height(with(LocalDensity.current) { pull.height.toDp() })
      }
      Column(Modifier.fillMaxWidth().then(height).then(if (canPull) Modifier.nestedScroll(pull.scrolls) else Modifier)) {
        Column(if (canPull) Modifier.fillMaxWidth().draggable(pull.drags, Orientation.Vertical, onDragStopped = { pull.settle(it) }) else Modifier.fillMaxWidth()) {
          if (canPull) PanelHandle(pull)
          tabs()
        }
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).testTag("editor-panel").verticalScroll(scroll).padding(bottom = 8.dp)) { panel() }
      }
    }
  }
}

@Composable
private fun ToolTabs(tools: List<EditorTool>, shown: EditorTool, onPick: (EditorTool) -> Unit) {
  // At a large font the tools scroll rather than break their names; otherwise they sit in the middle.
  // Four side by side with their icons are wider than a phone, so then the names go under the icons.
  val stacked = tools.size > 3
  Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp).selectableGroup()) {
      for (tool in tools) {
        val selected = tool == shown
        val color = if (selected) MaterialTheme.colorScheme.primary else OnPhoto.content.copy(alpha = .7f)
        val icon = @Composable {
          Icon(
            when (tool) {
              EditorTool.Looks -> EditorIcons.Looks
              EditorTool.Crop -> EditorIcons.Crop
              EditorTool.Adjust -> EditorIcons.Adjust
              EditorTool.Trim -> EditorIcons.Trim
              EditorTool.Portrait -> EditorIcons.Portrait
              EditorTool.Markup -> EditorIcons.Markup
            },
            null, tint = color,
          )
        }
        val name = @Composable { modifier: Modifier ->
          Text(
            tr(
              when (tool) {
                EditorTool.Looks -> S.editor_looks
                EditorTool.Crop -> S.crop
                EditorTool.Adjust -> S.editor_adjust
                EditorTool.Trim -> S.editor_trim
                EditorTool.Portrait -> S.editor_portrait
                EditorTool.Markup -> S.editor_markup
              },
            ),
            modifier, color = color, style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false,
          )
        }
        val tab = Modifier.heightIn(min = 48.dp).selectable(selected, role = Role.Tab) { onPick(tool) }
          .padding(horizontal = if (stacked) 12.dp else 16.dp).testTag("tool-${tool.name}")
        if (stacked) {
          Column(tab, verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            icon()
            name(Modifier)
          }
        } else {
          Row(tab, verticalAlignment = Alignment.CenterVertically) {
            icon()
            name(Modifier.padding(start = 8.dp))
          }
        }
      }
    }
  }
}

/** The unedited photo, its colours drawn live, a frame after the other. */
@Composable
private fun PhotoPreview(
  open: OpenEdit, ready: EditorState.Ready, cropping: Boolean, guide: CropGuideChoice, ports: EditorPorts, modifier: Modifier, hasPortrait: Boolean,
  isWhole: Boolean, pad: (@Composable (FramePlace) -> Unit)?, onTap: ((Float, Float, PhotoSize) -> Unit)?,
) {
  val window = LocalWindowInfo.current.containerSize
  val longest = max(window.width, window.height).coerceIn(720, MAX_PICTURE)
  val source by produceState<Bitmap?>(null, open) {
    value = try {
      open.picture(ports, longest)
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      null
    }
  }
  val bitmap = source ?: return Box(modifier)
  val drawing = LocalDrawing.current
  val renderer = remember(bitmap) { AdjustRenderer(bitmap, on = drawing) }
  androidx.compose.runtime.DisposableEffect(renderer) { onDispose { renderer.release() } }
  var shown by remember(renderer) { mutableStateOf(renderer.original) }
  LaunchedEffect(bitmap) { open.samples = withContext(drawing) { Samples(bitmap) } }
  val adjust = ready.draft.adjust
  // A blur takes too long to follow a finger at full size: while it moves, a smaller copy is drawn.
  val small by produceState<AdjustRenderer?>(null, bitmap, hasPortrait) {
    val made = if (hasPortrait) withContext(drawing) { bitmap.shrunk(DRAFT).takeIf { it !== bitmap }?.let { AdjustRenderer(it, on = drawing) } } else null
    value = made
    awaitDispose { made?.release() }
  }
  // A photo without a known size is drawn by its picture's, and offers no crop.
  val size = ready.size ?: PhotoSize(bitmap.width, bitmap.height)
  val latest by androidx.compose.runtime.rememberUpdatedState(Drawn.of(ready.draft, size, open.depthReady?.map, open.showsDepth, isHeld = ready.history.before != null))
  LaunchedEffect(renderer, small) {
    val draft = small
    snapshotFlow { latest }.conflate().collect { look ->
      val depth = look.depth
      val degrees = look.adjust.straighten
      if (look.showsDepth) {
        shown = (draft ?: renderer).depthPicture(depth!!, degrees)
      } else if (depth != null && draft != null && !renderer.holds(look.adjust.portrait, degrees, depth)) {
        shown = draft.render(look.adjust, look.region, depth, look.loupes)
        withFrameNanos { }
        // At full size once the finger rests, and no further once it moves on.
        coroutineScope {
          val full = async {
            delay(REST_MS)
            renderer.render(look.adjust, look.region, depth, look.loupes)
          }
          val moved = launch {
            snapshotFlow { latest }.first { it != look }
            full.cancel()
          }
          try {
            shown = full.await()
          } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
          }
          moved.cancel()
        }
      } else {
        shown = renderer.render(look.adjust, look.region, depth, look.loupes)
      }
      // The other buffer is written next; this one is drawn in the coming frame first.
      withFrameNanos { }
    }
  }
  val appear = remember(bitmap) { Animatable(0f) }
  val policy = LocalMotionPolicy.current
  LaunchedEffect(bitmap) { policy.fading { appear.animateTo(1f, policy.fade()) } }
  val draft: EditDraft = ready.draft
  val frame = CropFrame(size, draft.transform.orientation, draft.transform.crop, draft.ratio)
  PhotoCanvas(
    shown, adjust.straighten, frame, cropping, isWhole, guide, open.straightening,
    onMove = { start, grip, dx, dy -> open.session.move(draft.cropped(frame.dragged(start, grip, dx, dy))) },
    onSettle = open.session::settle,
    modifier = modifier.graphicsLayer { alpha = appear.value },
    tapped = open.tapped,
    onTap = onTap?.let { tap -> { x, y -> tap(x, y, size) } },
    marks = if (open.showsDepth) emptyList() else draft.marks,
    loupes = if (open.showsDepth) emptyList() else Loupe.of(draft.marks, size.width.toDouble(), size.height.toDouble()),
    pad = pad,
  )
}

/** What the preview is made of. Two of the same are drawn once. */
private data class Drawn(val adjust: Adjust, val region: CropBox, val depth: DepthMap?, val showsDepth: Boolean, val loupes: List<Loupe> = emptyList()) {
  companion object {
    /** Magnifiers under a finger ([isHeld]) are the canvas' to draw, at once. */
    fun of(draft: EditDraft, size: PhotoSize, depth: DepthMap?, showsDepth: Boolean, isHeld: Boolean): Drawn {
      val adjust = draft.adjust
      if (showsDepth && depth != null) return Drawn(Adjust(straighten = adjust.straighten), CropBox.Whole, depth, true)
      val region = if (adjust.vignette == 0.0) CropBox.Whole else draft.transform.crop
      val loupes = if (isHeld) emptyList() else Loupe.of(draft.marks, size.width.toDouble(), size.height.toDouble())
      // A portrait is worked out on the straightened photo, as on the server.
      if (depth != null && adjust.portrait.isActive) return Drawn(adjust, region, depth, false, loupes)
      // Without a vignette or a magnifier neither the crop nor the straightening changes the pixels: the canvas draws those.
      return Drawn(if (adjust.vignette == 0.0 && loupes.isEmpty()) adjust.colours() else adjust, region, null, false, loupes)
    }
  }
}

/** The size depth is worked out at, which a slider's portrait is drawn at. */
private const val DRAFT = 640
private const val REST_MS = 150L

/** Large enough for a tablet's screen, small enough to draw colours live. */
private const val MAX_PICTURE = 2048
