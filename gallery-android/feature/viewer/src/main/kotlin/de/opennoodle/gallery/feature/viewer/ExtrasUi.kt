package de.opennoodle.gallery.feature.viewer

import android.content.Context
import android.graphics.Bitmap
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.rest.extras.MomentPerson
import de.opennoodle.gallery.core.rest.extras.VideoMoment
import de.opennoodle.gallery.core.rest.extras.momentTime
import de.opennoodle.gallery.core.rest.extras.starredMoment
import de.opennoodle.gallery.feature.viewer.spatial.TiltTracker
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy

/**
 * What moves the scene while it is shown and the app is in front: a frame at a time, the phone's tilt, and the sway when nothing
 * else did. Nothing runs while it is not shown (spec 6.3: Spatial Scene and the memory player are the only loops while idle).
 */
@Composable
internal fun SceneMotion(spatial: SpatialState) {
  val reduced = LocalMotionPolicy.current.reduced
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(spatial, reduced, lifecycle) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      while (true) withFrameNanos { spatial.step(it, reduced) }
    }
  }
  val context = LocalContext.current
  DisposableEffect(spatial, lifecycle) {
    val sensors = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    val accelerometer = sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    val tracker = TiltTracker()
    val listener = object : SensorEventListener {
      override fun onSensorChanged(event: SensorEvent) {
        tracker.update(event.values[0], event.values[1], event.values[2])
        spatial.tilted(tracker.x, tracker.y, System.nanoTime())
      }

      override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }
    val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_RESUME -> {
          tracker.reset()
          accelerometer?.let { sensors.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME) }
        }
        Lifecycle.Event.ON_PAUSE -> sensors?.unregisterListener(listener)
        else -> Unit
      }
    }
    lifecycle.addObserver(observer)
    onDispose {
      lifecycle.removeObserver(observer)
      sensors?.unregisterListener(listener)
    }
  }
}

/**
 * Who is in the open video, and the moments of the one chosen: each a picture of their face at that moment and its time, the one
 * the detector was surest of starred. A tap pauses the video there with the face boxed (`video_moments.widgets.dart`). It lies
 * above the video's controls, as the details' people row does in Flutter.
 */
@Composable
internal fun MomentsPanel(stage: ViewerStage, moments: MomentsState, row: RowKey, player: Player, online: Boolean) {
  val people = moments.peopleOf(row)
  if (people.isEmpty()) return
  val open = moments.open?.takeIf { it.first == row }?.second
  Column(
    Modifier.widthIn(max = 620.dp).fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp)
      .background(OnPhoto.scrim, MaterialTheme.shapes.medium).padding(vertical = 8.dp).testTag("viewer-moments"),
  ) {
    Text(
      tr(S.video_moments_people), Modifier.padding(horizontal = 14.dp).semantics { heading() }, color = OnPhoto.content.copy(.8f),
      style = MaterialTheme.typography.labelMedium,
    )
    LazyRow(contentPadding = PaddingValues(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      items(people, key = { "${it.person}" }) { person -> PersonChip(stage, person, person.person == open) { moments.choose(row, person) } }
    }
    val chosen = people.firstOrNull { it.person == open } ?: return@Column
    val key = row to chosen.person
    val list = moments.moments[key]
    when {
      list == null && moments.failed[key] == true -> Text(
        tr(if (online) S.error_title else S.video_moments_need_server), Modifier.padding(horizontal = 14.dp, vertical = 8.dp), color = OnPhoto.content,
        style = MaterialTheme.typography.bodySmall,
      )
      list == null -> Box(Modifier.fillMaxWidth().heightIn(min = 92.dp), Alignment.Center) {
        CircularProgressIndicator(Modifier.size(24.dp).clearAndSetSemantics { }, color = OnPhoto.content, strokeWidth = 2.dp)
      }
      list.isEmpty() -> Text(tr(S.video_person_sightings_none), Modifier.padding(horizontal = 14.dp, vertical = 8.dp).testTag("viewer-moments-none"), color = OnPhoto.content, style = MaterialTheme.typography.bodySmall)
      else -> {
        Text(tr(S.video_face_sightings_count, "count" to list.size), Modifier.padding(horizontal = 14.dp, vertical = 4.dp), color = OnPhoto.content.copy(.8f), style = MaterialTheme.typography.bodySmall)
        val starred = remember(list) { starredMoment(list) }
        LazyRow(contentPadding = PaddingValues(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          items(list, key = { it.key }) { moment ->
            val active = moments.box?.let { it.row == row && it.time == moment.time && it.box == moment.box } == true
            MomentTile(stage, moment, active, moment.key == starred) { moments.show(row, moment, player) }
          }
        }
      }
    }
  }
}

@Composable
private fun PersonChip(stage: ViewerStage, person: MomentPerson, selected: Boolean, onClick: () -> Unit) {
  val haptics = LocalHaptics.current
  val side = with(LocalDensity.current) { 32.dp.roundToPx() }
  var face by remember(person.person) { mutableStateOf<Bitmap?>(null) }
  LaunchedEffect(person.person) { face = runCatching { stage.extras.face(person.person, side) }.getOrNull() }
  val name = person.name.ifEmpty { tr(S.unknown) }
  Row(
    Modifier.clip(CircleShape).background(if (selected) OnPhoto.content else OnPhoto.content.copy(.14f)).heightIn(min = 48.dp)
      .clickable(role = Role.Tab) {
        haptics.play(Haptic.Tick)
        onClick()
      }
      .semantics(mergeDescendants = true) {
        this.selected = selected
        contentDescription = name
      }
      .padding(start = 6.dp, end = 14.dp).testTag("viewer-moments-person"),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.size(32.dp).clip(CircleShape).background(Color.DarkGray)) {
      face?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
    Text(name, Modifier.padding(start = 8.dp), color = if (selected) Color.Black else OnPhoto.content, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}

@Composable
private fun MomentTile(stage: ViewerStage, moment: VideoMoment, active: Boolean, starred: Boolean, onClick: () -> Unit) {
  val side = with(LocalDensity.current) { 64.dp.roundToPx() }
  var picture by remember(moment.key) { mutableStateOf<Bitmap?>(null) }
  LaunchedEffect(moment.key) { picture = runCatching { stage.extras.momentPicture(moment, side) }.getOrNull() }
  val time = momentTime(moment.time)
  val label = tr(S.video_face_sightings_show_at, "time" to time)
  Column(
    Modifier.clip(MaterialTheme.shapes.medium).clickable(role = Role.Button, onClick = onClick)
      .semantics(mergeDescendants = true) {
        contentDescription = label
        selected = active
      }
      .padding(2.dp).testTag("viewer-moment"),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Box(
      Modifier.size(64.dp).clip(MaterialTheme.shapes.small).border(2.dp, if (active) OnPhoto.content else Color.Transparent, MaterialTheme.shapes.small)
        .background(Color.DarkGray),
    ) {
      picture?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
      if (starred) {
        Box(Modifier.align(Alignment.TopEnd).padding(3.dp).background(OnPhoto.scrim, CircleShape).padding(2.dp).testTag("viewer-moment-best")) {
          Icon(ViewerIcons.Star, null, Modifier.size(12.dp), tint = STAR)
        }
      }
    }
    Text(time, Modifier.padding(top = 4.dp), color = OnPhoto.content, style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"))
  }
}

/** The face at the moment a tap went to: a white rounded box, the rest of the frame dimmed. Over the video, as large as it is drawn. */
@Composable
internal fun FaceBoxLayer(box: FaceBox?, modifier: Modifier) {
  if (box == null) return
  Canvas(modifier.testTag("viewer-face-box")) {
    val (l, t, r, b) = box.box.within(size.width, size.height).toList()
    val radius = 8.dp.toPx()
    val dim = Path().apply {
      fillType = PathFillType.EvenOdd
      addRect(androidx.compose.ui.geometry.Rect(Offset.Zero, size))
      addRoundRect(androidx.compose.ui.geometry.RoundRect(l, t, r, b, CornerRadius(radius)))
    }
    drawPath(dim, Color.Black.copy(.4f))
    drawRoundRect(Color.White, Offset(l, t), Size(r - l, b - t), CornerRadius(radius), style = Stroke(3.dp.toPx()))
  }
}
