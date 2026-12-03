package de.opennoodle.gallery.feature.editor

import android.view.TextureView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import de.opennoodle.gallery.core.rest.editor.Trim
import de.opennoodle.gallery.ui.design.components.ActionRow
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.design.strings.tr
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** "0:01.5", as the web's trim tool writes times (`TrimManager.formatTime`). */
internal fun clock(ms: Long): String {
  val tenths = (ms.coerceAtLeast(0) + 50) / 100
  val minutes = tenths / 600
  val seconds = (tenths % 600) / 10
  return "$minutes:${seconds.toString().padStart(2, '0')}.${tenths % 10}"
}

/**
 * The video as it plays, from the original; it plays within the kept part and stops at its end, back at its start. Its place is
 * read once a frame while it plays, and not at all while it rests.
 */
@Composable
internal fun TrimPreview(clip: EditorClip?, trim: Trim, playing: Boolean, position: (Long) -> Unit, stopped: () -> Unit, modifier: Modifier = Modifier) {
  val kept by rememberUpdatedState(trim)
  val tell by rememberUpdatedState(position)
  val stop by rememberUpdatedState(stopped)
  Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    if (clip == null) return@Box
    AndroidView(
      factory = { context -> TextureView(context).also { view -> clip.start(view) { } } },
      modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).testTag("trim-video"),
    )
    DisposableEffect(clip) { onDispose { clip.release() } }
    LaunchedEffect(clip, playing) {
      while (playing) {
        withFrameMillis { }
        val at = clip.position
        if (!clip.isPlaying || at >= kept.endMs || at < kept.startMs - 250) {
          clip.play(false)
          clip.seek(kept.startMs)
          tell(kept.startMs)
          stop()
          break
        }
        tell(at)
      }
    }
  }
}

/**
 * The timeline with its two handles (`trim-timeline.svelte`): dragged, or set as values by a screen reader. Time runs left to
 * right in either direction of writing, as media players do.
 */
@Composable
internal fun TrimPanel(
  trim: Trim,
  position: Long,
  playing: Boolean,
  enabled: Boolean,
  onMove: (Trim) -> Unit,
  onSettle: () -> Unit,
  onSeek: (Long) -> Unit,
  onPlay: () -> Unit,
  onWhole: () -> Unit,
) {
  val current by rememberUpdatedState(trim)
  Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      RoundButton(if (playing) EditorIcons.Pause else EditorIcons.Play, tr(if (playing) S.pause else S.play), "trim-play", tint = OnPhoto.content, enabled = enabled, onClick = onPlay)
      Text("${tr(S.editor_trim_in)} ${clock(trim.startMs)}", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
      Text("${tr(S.editor_trim_out)} ${clock(trim.endMs)}", style = MaterialTheme.typography.labelLarge)
    }
    val timeline = tr(S.editor_trim_timeline_label)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
      BoxWithConstraints(Modifier.fillMaxWidth().height(56.dp).testTag("trim-timeline").semantics { contentDescription = timeline }) {
        val density = LocalDensity.current
        val width = with(density) { maxWidth.toPx() }
        val handle = with(density) { 16.dp.toPx() }
        val reach = with(density) { 32.dp.toPx() }
        fun x(ms: Long) = handle + (width - 2 * handle) * ms / trim.lengthMs.coerceAtLeast(1)
        fun ms(x: Float) = ((x - handle) / (width - 2 * handle) * trim.lengthMs).roundToLong().coerceIn(0, trim.lengthMs)
        var dragging by remember { mutableStateOf<Boolean?>(null) }
        var from by remember { mutableLongStateOf(0) }
        val primary = MaterialTheme.colorScheme.primary
        Canvas(
          Modifier.fillMaxSize()
            .pointerInput(enabled) {
              if (!enabled) return@pointerInput
              detectTapGestures { onSeek(ms(it.x).coerceIn(current.startMs, current.endMs)) }
            }
            .pointerInput(enabled) {
              if (!enabled) return@pointerInput
              var total = 0f
              detectDragGestures(
                onDragStart = { at ->
                  val toStart = abs(at.x - x(current.startMs))
                  val toEnd = abs(at.x - x(current.endMs))
                  dragging = if (minOf(toStart, toEnd) > reach) null else toStart <= toEnd
                  from = if (dragging == true) current.startMs else current.endMs
                  total = 0f
                },
                onDragEnd = {
                  if (dragging != null) onSettle()
                  dragging = null
                },
                onDragCancel = {
                  if (dragging != null) onSettle()
                  dragging = null
                },
              ) { change, amount ->
                val start = dragging ?: return@detectDragGestures
                change.consume()
                total += amount.x
                val at = (from + total / (width - 2 * handle) * current.lengthMs).roundToLong()
                onMove(if (start) current.startingAt(at) else current.endingAt(at))
              }
            },
        ) {
          val top = size.height * .2f
          val bar = size.height * .6f
          drawRoundRect(OnPhoto.content.copy(alpha = .18f), Offset(handle, top), Size(size.width - 2 * handle, bar), CornerRadius(8f))
          drawRect(primary.copy(alpha = .35f), Offset(x(trim.startMs), top), Size(x(trim.endMs) - x(trim.startMs), bar))
          for (edge in listOf(trim.startMs, trim.endMs)) {
            drawRoundRect(primary, Offset(x(edge) - handle / 2, top - 6f), Size(handle, bar + 12f), CornerRadius(6f))
          }
          val play = x(position.coerceIn(0, trim.lengthMs))
          drawLine(OnPhoto.content, Offset(play, 0f), Offset(play, size.height), 4f)
        }
        // The handles as a screen reader finds them, over the canvas and taking no touch of their own.
        Box(Modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
          for ((start, at) in listOf(true to trim.startMs, false to trim.endMs)) {
            val label = tr(if (start) S.editor_trim_handle_start else S.editor_trim_handle_end)
            Box(
              Modifier.absoluteOffset { IntOffset((x(at) - reach / 2).roundToInt(), 0) }.size(with(density) { reach.toDp() }, 56.dp)
                .testTag(if (start) "trim-start" else "trim-end")
                .semantics {
                  contentDescription = label
                  stateDescription = clock(at)
                  progressBarRangeInfo = ProgressBarRangeInfo(at.toFloat() / trim.lengthMs, 0f..1f)
                  if (enabled) {
                    setProgress { target ->
                      val to = (target * trim.lengthMs).roundToLong()
                      onMove(if (start) current.startingAt(to) else current.endingAt(to))
                      onSettle()
                      true
                    }
                  }
                },
            )
          }
        }
      }
    }
    Text("${tr(S.editor_trim_trimmed_duration)} ${clock(trim.keptMs)}", style = MaterialTheme.typography.bodyMedium)
  }
  // Its reset, like every tool's: red, as it removes the trim.
  ActionRow(EditorIcons.Reset, tr(S.editor_trim_reset_to_full_duration), "trim-whole", Modifier.padding(top = 4.dp), enabled = enabled && !trim.isWhole, danger = true, onClick = onWhole)
}
