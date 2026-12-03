package de.opennoodle.gallery.feature.editor

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.rest.editor.CropFrame
import de.opennoodle.gallery.core.rest.editor.EditDraft
import de.opennoodle.gallery.core.rest.editor.EditorState
import de.opennoodle.gallery.core.rest.editor.PhotoSize
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.EmptyState
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.Notice
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.components.RoundButton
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
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min

/** Over everything, above the viewer: back reaches it first. While it [onCovers], nothing beneath is drawn. */
@Composable
fun EditorOverlay(stage: EditorStage, onCovers: (Boolean) -> Unit, modifier: Modifier = Modifier) {
  val open = stage.opened
  if (open == null) {
    LaunchedEffect(Unit) { onCovers(false) }
    return
  }
  LaunchedEffect(open) { onCovers(true) }
  key(open) {
    CompositionLocalProvider(LocalBackDepth provides LocalBackDepth.current + 1) {
      EditorScreen(open, stage, modifier)
    }
  }
}

internal val AppError.isServerAway: Boolean
  get() = this == AppError.Offline || this == AppError.Unreachable || this == AppError.LocalNetworkNotAllowed || this == AppError.UnverifiedNetwork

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
  val online by stage.ports.online.collectAsState()
  val scope = rememberCoroutineScope()
  val haptics = LocalHaptics.current
  var asking by remember { mutableStateOf(false) }

  val ready = state as? EditorState.Ready
  fun leave() {
    if (ready != null && ready.hasChanges && !ready.saving) asking = true else stage.close()
  }
  OnBack(BackLayer.Page) { leave() }

  LaunchedEffect(state) {
    if (state == EditorState.Saved) {
      haptics.play(Haptic.Confirm)
      stage.ports.saved(open.photo)
      stage.close()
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
          onUndo = open.session::undo,
          onRedo = open.session::redo,
          onSave = {
            scope.launch {
              if (open.session.save() != null) haptics.play(Haptic.Reject)
            }
          },
        )
        when (val now = state) {
          EditorState.Loading, EditorState.Saved -> Box(Modifier.fillMaxSize())
          is EditorState.Failed -> Failure(now.error, onRetry = open.session::load)
          is EditorState.Ready -> Ready(open, now, online, wide, stage.ports)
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
private fun TopBar(ready: EditorState.Ready?, online: Boolean, onClose: () -> Unit, onUndo: () -> Unit, onRedo: () -> Unit, onSave: () -> Unit) {
  Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 6.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
    Arrangement.spacedBy(4.dp), Alignment.CenterVertically,
  ) {
    RoundButton(Icons.Close, tr(S.close), "editor-close", tint = OnPhoto.content, onClick = onClose)
    Text(
      tr(S.edit), Modifier.weight(1f).padding(start = 4.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge, maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
    val idle = ready != null && !ready.saving
    RoundButton(EditorIcons.Undo, tr(S.undo), "undo", tint = OnPhoto.content, enabled = idle && ready.history.canUndo, onClick = onUndo)
    RoundButton(EditorIcons.Redo, tr(S.redo), "redo", tint = OnPhoto.content, enabled = idle && ready.history.canRedo, onClick = onRedo)
    // Saving says so on the button itself: no spinner over the photo (6.8).
    MainButton(
      tr(S.save), onSave, Modifier.padding(start = 4.dp).testTag("save"), enabled = idle && online && ready.hasChanges, busy = ready?.saving == true, fill = false,
    )
  }
}

@Composable
private fun Failure(error: AppError, onRetry: () -> Unit) {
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
    action = if (error.isServerAway || error == AppError.Unreachable) tr(S.retry) else null, actionTag = "retry", onAction = onRetry,
  )
}

@Composable
private fun Ready(open: OpenEdit, ready: EditorState.Ready, online: Boolean, wide: Boolean, ports: EditorPorts) {
  val tools = EditorTool.of(ready.tools)
  val tool = tools.getOrElse(open.tool) { tools.first() }
  val enabled = !ready.saving
  // Something to know first, or what went wrong.
  val (notice, failed) = when {
    !online -> tr(S.editor_offline_kept) to false
    ready.error != null -> ready.error!!.let {
      if (it.isServerAway) tr(S.editor_offline_kept) to false
      else (if (it is AppError.Validation && !it.message.isNullOrBlank()) ServerText.line(it.message) else tr(S.editor_edits_applied_error)) to true
    }
    ready.transformsLocked && tool == EditorTool.Crop -> tr(S.editor_newer_edits) to false
    else -> null to false
  }
  var position by remember { mutableLongStateOf(ready.draft.trim?.startMs ?: 0) }
  val clip = remember(open) { if (ready.tools.trim) ports.clip(open.photo) else null }
  var playing by remember { mutableStateOf(false) }

  val preview: @Composable (Modifier) -> Unit = { modifier ->
    if (tool == EditorTool.Trim) {
      TrimPreview(clip, ready.draft.trim!!, playing, { position = it }, { playing = false }, modifier)
    } else {
      PhotoPreview(open, ready, tool == EditorTool.Crop && !ready.transformsLocked && enabled, ports, modifier)
    }
  }
  val panel: @Composable () -> Unit = {
    Column(Modifier.fillMaxWidth()) {
      if (notice != null) {
        val place = Modifier.padding(horizontal = 20.dp, vertical = 8.dp).testTag("editor-notice")
        if (failed) Problem(notice, place) else Notice(notice, place, warning = false)
      }
      if (tools.size > 1) ToolTabs(tools, tool) { open.tool = tools.indexOf(it) }
      val draft = ready.draft
      val session = open.session
      when (tool) {
        EditorTool.Crop -> CropPanel(
          draft.ratio, enabled && !ready.transformsLocked && ready.size != null,
          onTurn = { session.change(draft.turned(it)) },
          onFlipHorizontally = { session.change(draft.flippedHorizontally()) },
          onFlipVertically = { session.change(draft.flippedVertically()) },
          onRatio = { ratio ->
            val frame = ready.size?.let { CropFrame(it, draft.transform.orientation, draft.transform.crop, draft.ratio).shaped(ratio) }
            session.change(draft.copy(ratio = ratio, transform = draft.transform.copy(crop = frame?.crop ?: draft.transform.crop)))
          },
        )
        EditorTool.Adjust -> AdjustPanel(
          draft.adjust, enabled, onMove = { session.move(draft.copy(adjust = it)) }, onSettle = session::settle,
          onChange = { session.change(draft.copy(adjust = it)) },
        )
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
          onWhole = { session.change(draft.copy(trim = trim.whole())) },
        ) }
      }
      // A video's own reset is "Reset to full duration".
      if (tool != EditorTool.Trim) ResetRow(enabled && ready.canReset, session::reset)
    }
  }

  if (wide) {
    Row(Modifier.fillMaxSize()) {
      preview(Modifier.weight(1f).fillMaxHeight())
      Column(Modifier.width(380.dp).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center) { panel() }
    }
  } else {
    Column(Modifier.fillMaxSize()) {
      preview(Modifier.weight(1f).fillMaxWidth())
      Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()).padding(bottom = 8.dp)) { panel() }
    }
  }
}

@Composable
private fun ToolTabs(tools: List<EditorTool>, shown: EditorTool, onPick: (EditorTool) -> Unit) {
  // At a large font the tools scroll rather than break their names; otherwise they sit in the middle.
  Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp).selectableGroup()) {
      for (tool in tools) {
        val selected = tool == shown
        val color = if (selected) MaterialTheme.colorScheme.primary else OnPhoto.content.copy(alpha = .7f)
        Row(
          Modifier.heightIn(min = 48.dp).selectable(selected, role = Role.Tab) { onPick(tool) }.padding(horizontal = 16.dp).testTag("tool-${tool.name}"),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(
            when (tool) {
              EditorTool.Crop -> EditorIcons.Crop
              EditorTool.Adjust -> EditorIcons.Adjust
              EditorTool.Trim -> EditorIcons.Trim
            },
            null, tint = color,
          )
          Text(
            tr(
              when (tool) {
                EditorTool.Crop -> S.crop
                EditorTool.Adjust -> S.editor_adjust
                EditorTool.Trim -> S.editor_trim
              },
            ),
            Modifier.padding(start = 8.dp), color = color, style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false,
          )
        }
      }
    }
  }
}

/** The unedited photo, its colours drawn live, a frame after the other. */
@Composable
private fun PhotoPreview(open: OpenEdit, ready: EditorState.Ready, cropping: Boolean, ports: EditorPorts, modifier: Modifier) {
  val window = LocalWindowInfo.current.containerSize
  val longest = max(window.width, window.height).coerceIn(720, MAX_PICTURE)
  val source by produceState<Bitmap?>(null, open.photo) {
    value = try {
      ports.picture(open.photo, longest)
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      null
    }
  }
  val bitmap = source ?: return Box(modifier)
  val renderer = remember(bitmap) { AdjustRenderer(bitmap) }
  androidx.compose.runtime.DisposableEffect(renderer) { onDispose { renderer.release() } }
  var shown by remember(renderer) { mutableStateOf(renderer.original) }
  val adjust = ready.draft.adjust
  val latest by androidx.compose.runtime.rememberUpdatedState(adjust)
  LaunchedEffect(renderer) {
    snapshotFlow { latest }.conflate().collect {
      shown = renderer.render(it)
      // The other buffer is written next; this one is drawn in the coming frame first.
      withFrameNanos { }
    }
  }
  val appear = remember(bitmap) { Animatable(0f) }
  val policy = LocalMotionPolicy.current
  LaunchedEffect(bitmap) { policy.fading { appear.animateTo(1f, policy.fade()) } }
  // A photo without a known size is drawn by its picture's, and offers no crop.
  val size = ready.size ?: PhotoSize(bitmap.width, bitmap.height)
  val draft: EditDraft = ready.draft
  val frame = CropFrame(size, draft.transform.orientation, draft.transform.crop, draft.ratio)
  PhotoCanvas(
    shown, frame, cropping,
    onMove = { start, grip, dx, dy -> open.session.move(draft.cropped(frame.dragged(start, grip, dx, dy))) },
    onSettle = open.session::settle,
    modifier = modifier.graphicsLayer { alpha = appear.value },
  )
}

/** Large enough for a tablet's screen, small enough to draw colours live. */
private const val MAX_PICTURE = 2048
