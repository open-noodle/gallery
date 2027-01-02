package de.opennoodle.gallery.feature.incoming

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import de.opennoodle.gallery.core.image.AndroidDecode
import de.opennoodle.gallery.core.image.ImageError
import de.opennoodle.gallery.core.image.formatOf
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.Notice
import de.opennoodle.gallery.ui.design.components.StatusIcons
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import kotlin.math.max

/**
 * A photo or video another app asked this one to show ("open with"): shown from its copy, imported nowhere, with Upload. Flutter
 * opens it in its viewer as an asset of the phone where it guesses one; here it is always the file that was handed over.
 */
@Composable
fun OpenedFilePage(state: IncomingState?, copy: File?, actions: IncomingActions, modifier: Modifier = Modifier) {
  val file = state?.rows?.firstOrNull()?.file
  // design: the photo's own black backdrop, as in the viewer
  Box(modifier.fillMaxSize().background(Color.Black).testTag("opened-file")) {
    when {
      state == null || file == null || state.phase == Phase.Preparing -> Unit
      copy == null || file.problem != null -> Unreadable(file.problem)
      file.isVideo -> Video(copy)
      else -> Picture(copy)
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding(), verticalArrangement = Arrangement.SpaceBetween) {
      Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).background(OnPhoto.scrim), verticalAlignment = Alignment.CenterVertically) {
        RoundButton(Icons.Back, tr(S.back), "back", tint = OnPhoto.content, onClick = actions::leave)
        Text(
          file?.name.orEmpty(), Modifier.weight(1f).padding(end = 16.dp).semantics { heading() }, OnPhoto.content, maxLines = 1, overflow = TextOverflow.Ellipsis,
          style = MaterialTheme.typography.titleMedium,
        )
      }
      if (state != null && file != null && file.problem == null) Bottom(state, actions)
    }
  }
}

@Composable
private fun Bottom(state: IncomingState, actions: IncomingActions) {
  val upload = state.rows.first().upload
  Column(
    Modifier.fillMaxWidth().background(OnPhoto.scrim).padding(16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally,
  ) {
    if (!state.online && upload?.isOnItsWay == true) Notice(tr(S.incoming_offline), Modifier.widthIn(max = 528.dp), warning = false)
    val modifier = Modifier.widthIn(max = 528.dp)
    when (upload) {
      null -> if (state.mayUpload) MainButton(tr(S.upload), actions::upload, modifier.testTag("upload"))
      UploadState.Waiting, is UploadState.Running -> MainButton(tr(S.uploading), {}, modifier.testTag("uploading"), busy = true)
      UploadState.Uploaded -> Row(modifier.semantics(mergeDescendants = true) {}.testTag("uploaded"), verticalAlignment = Alignment.CenterVertically) {
        Icon(StatusIcons.CloudDone, null, Modifier.padding(end = 8.dp), tint = OnPhoto.content)
        Text(tr(S.upload_status_uploaded), color = OnPhoto.content)
      }
      is UploadState.Failed -> MainButton(listOfNotNull(tr(S.failed), upload.reason).joinToString(": ") + " · " + tr(S.retry), actions::retry, modifier.testTag("retry"))
      UploadState.Unknown -> Unit
    }
  }
}

@Composable
private fun Unreadable(problem: Problem?) {
  Text(
    if (problem == Problem.TooLarge) tr(S.incoming_too_large) else tr(S.opened_file_unreadable), Modifier.fillMaxSize().padding(32.dp).testTag("unreadable"),
    OnPhoto.content, style = MaterialTheme.typography.bodyLarge,
  )
}

/** Fitted, and as large as two screens at most; two fingers zoom it, two taps put it back. */
@Composable
private fun Picture(copy: File) {
  BoxWithConstraints(Modifier.fillMaxSize(), Alignment.Center) {
    val most = with(LocalDensity.current) { (max(maxWidth.toPx(), maxHeight.toPx()) * 2).toInt() }
    val picture by produceState<Result<Bitmap>?>(null, copy) { value = withContext(Dispatchers.IO) { decode(copy, most) } }
    val bitmap = picture?.getOrNull()
    WindowHdr(bitmap != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !bitmap.isRecycled && bitmap.hasGainmap())
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val shown = remember(bitmap) { bitmap?.asImageBitmap() }
    when {
      picture?.isFailure == true -> Unreadable(null)
      shown != null -> Image(
        shown, null,
        Modifier.fillMaxSize().testTag("picture")
          .pointerInput(Unit) {
            detectTransformGestures { _, pan, zoom, _ ->
              scale = (scale * zoom).coerceIn(1f, 8f)
              offset = if (scale == 1f) Offset.Zero else offset + pan
            }
          }
          .pointerInput(Unit) { detectTapGestures(onDoubleTap = { scale = 1f; offset = Offset.Zero }) }
          .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y },
      )
    }
  }
}

private fun decode(file: File, most: Int): Result<Bitmap> = try {
  Result.success(
    if (isJxl(file)) AndroidDecode.decode(file.readBytes(), most)
    else ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
      val larger = max(info.size.width, info.size.height)
      if (larger > most) decoder.setTargetSize(maxOf(1, info.size.width * most / larger), maxOf(1, info.size.height * most / larger))
    },
  )
} catch (e: IOException) {
  Result.failure(e)
} catch (e: ImageError) {
  Result.failure(e)
} catch (e: RuntimeException) {
  Result.failure(e)
}

internal fun isJxl(file: File): Boolean = try {
  FileInputStream(file).use { formatOf(it) == "image/jxl" }
} catch (_: IOException) {
  false
}

@Composable
private fun WindowHdr(isHdr: Boolean) {
  val activity = LocalContext.current.findActivity() ?: return
  val window = activity.window
  LaunchedEffect(window, isHdr) { window.colorMode = if (isHdr) ActivityInfo.COLOR_MODE_HDR else ActivityInfo.COLOR_MODE_DEFAULT }
  DisposableEffect(window) { onDispose { if (!activity.isChangingConfigurations) window.colorMode = ActivityInfo.COLOR_MODE_DEFAULT } }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
  is Activity -> this
  is ContextWrapper -> baseContext.findActivity()
  else -> null
}

/** Plays from its copy; pauses when the app is left, and a tap plays or pauses it. */
@OptIn(UnstableApi::class)
@Composable
private fun Video(copy: File) {
  val context = LocalContext.current
  val player = remember(copy) {
    ExoPlayer.Builder(context).setHandleAudioBecomingNoisy(true).build().apply {
      setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
      setMediaItem(MediaItem.fromUri(Uri.fromFile(copy)))
      prepare()
    }
  }
  var playing by remember { mutableStateOf(false) }
  var failed by remember { mutableStateOf(false) }
  var ratio by remember { mutableFloatStateOf(0f) }
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  DisposableEffect(player, lifecycle) {
    val listener = object : Player.Listener {
      override fun onIsPlayingChanged(isPlaying: Boolean) {
        playing = isPlaying
      }

      override fun onPlayerError(error: PlaybackException) {
        failed = true
      }

      override fun onVideoSizeChanged(size: VideoSize) {
        if (size.width > 0 && size.height > 0) ratio = size.width * size.pixelWidthHeightRatio / size.height
      }
    }
    val pause = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) player.pause() }
    player.addListener(listener)
    lifecycle.addObserver(pause)
    onDispose {
      lifecycle.removeObserver(pause)
      player.removeListener(listener)
      player.release()
    }
  }
  if (failed) return Unreadable(null)
  val label = tr(if (playing) S.pause else S.play)
  Box(
    Modifier.fillMaxSize().testTag("video").semantics {
      role = Role.Button
      contentDescription = label
      onClick(label) { if (player.isPlaying) player.pause() else player.play(); true }
    }.pointerInput(player) { detectTapGestures { if (player.isPlaying) player.pause() else player.play() } },
    Alignment.Center,
  ) {
    AndroidView(
      { TextureView(it).also(player::setVideoTextureView) },
      if (ratio > 0) Modifier.fillMaxWidth().aspectRatio(ratio, matchHeightConstraintsFirst = true) else Modifier.fillMaxSize(),
    )
    if (!playing) Icon(PlayIcon, null, Modifier.padding(24.dp), tint = OnPhoto.content)
  }
}

/** Material's play, which turns with the writing. */
private val PlayIcon: ImageVector = ImageVector.Builder("play", 24.dp, 24.dp, 24f, 24f, autoMirror = true)
  .addPath(addPathNodes("M8 5v14l11-7z"), fill = SolidColor(Color.Black)).build()
