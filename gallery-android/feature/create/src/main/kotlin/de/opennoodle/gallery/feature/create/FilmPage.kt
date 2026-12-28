package de.opennoodle.gallery.feature.create

import android.view.TextureView
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.create.Film
import de.opennoodle.gallery.core.model.create.MadeFilm
import de.opennoodle.gallery.ui.design.components.EmptyState
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.components.StatusIcons
import de.opennoodle.gallery.ui.design.components.SwitchRow
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.largePageBottom
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.design.theme.good
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.music.OwnSong
import de.opennoodle.gallery.ui.music.RecapMusicSheet
import de.opennoodle.gallery.ui.music.RecapTrack
import de.opennoodle.gallery.ui.music.words
import kotlinx.coroutines.flow.drop
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The film maker: the preview, the photos in it, and how it looks and sounds. */
@Composable
fun FilmPage(ports: CreatePorts, start: Route.Film, open: (Route) -> Unit, onBack: () -> Unit) {
  val shelf by ports.films.collectAsStateWithLifecycle()
  val films = shelf
  if (films == null || start.photos.size < Film.MIN_PHOTOS) {
    return LargePage(tr(S.create_film), onBack, Modifier.testTag("film")) { EmptyState(CreateIcons.Film, tr(S.film_too_few), null) }
  }
  val music = remember(ports) { ports.music() }
  val saver = remember(ports, films, music) { FilmModel.saver { FilmModel(ports, films, start, music, restored = it) } }
  FilmPage(rememberSaveable(ports, films, start, saver = saver) { FilmModel(ports, films, start, music) }, open, onBack)
}

@Composable
internal fun FilmPage(model: FilmModel, open: (Route) -> Unit, onBack: () -> Unit) {
  Sound(model)
  LaunchedEffect(model, model.chosen, model.shape) { model.load() }
  LaunchedEffect(model.shelf) { model.shelf.follow() }
  LaunchedEffect(model, model.isPlaying) { while (model.isPlaying) withInfiniteAnimationFrameNanos(model::tick) }
  val haptics = LocalHaptics.current
  LaunchedEffect(model.sending) {
    when (model.sending) {
      FilmModel.Sending.Sent -> haptics.play(Haptic.Confirm)
      FilmModel.Sending.Failed -> haptics.play(Haptic.Reject)
      FilmModel.Sending.None, FilmModel.Sending.Busy -> Unit
    }
  }
  LargePage(
    tr(S.create_film), onBack, Modifier.testTag("film"),
    actions = {
      val busy = model.sending == FilmModel.Sending.Busy
      MainButton(tr(S.film_make), { model.make() }, Modifier.testTag("film-make"), enabled = model.canMake || busy, busy = busy, fill = false, small = true)
    },
  ) {
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).imePadding(), Alignment.TopCenter) {
      val isWide = maxWidth >= 720.dp
      // All of it is seen at once, also on a phone that lies.
      val most = minOf(460.dp, maxHeight * .6f)
      val edges = Modifier.verticalScroll(rememberScrollState()).padding(top = largePageTop(), bottom = largePageBottom())
      if (isWide) {
        Row(edges.widthIn(max = 1100.dp).padding(horizontal = 6.dp), Arrangement.spacedBy(20.dp)) {
          Column(Modifier.weight(1f), Arrangement.spacedBy(18.dp)) { FilmAndPhotos(model, most, open) }
          Column(Modifier.widthIn(max = 340.dp).weight(.7f), Arrangement.spacedBy(22.dp)) { Design(model) }
        }
      } else {
        Column(edges.fillMaxWidth(), Arrangement.spacedBy(20.dp)) {
          FilmAndPhotos(model, most, open)
          Design(model)
        }
      }
    }
  }
}

/** Only while the page is in front. */
@Composable
private fun Sound(model: FilmModel) {
  val music = model.music
  LaunchedEffect(music, music.chosen) { music.play() }
  LaunchedEffect(model) { snapshotFlow { music.chosen }.drop(1).collect { model.songChanged() } }
  LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { model.stop() }
  // What plays videos is scarce: another app may need it.
  LifecycleEventEffect(Lifecycle.Event.ON_START) { model.follow() }
  LifecycleEventEffect(Lifecycle.Event.ON_STOP) { model.playing.close() }
  DisposableEffect(model) { onDispose(model::close) }
}

@Composable
private fun FilmAndPhotos(model: FilmModel, most: Dp, open: (Route) -> Unit) {
  val films by model.shelf.films.collectAsStateWithLifecycle()
  val made = films.filter { it.id in model.made }
  if (model.sending == FilmModel.Sending.Failed) Problem(tr(S.film_send_failed), Modifier.padding(horizontal = Side).testTag("film-send-failed"))
  if (made.isNotEmpty()) FilmList(made, open, Modifier.padding(horizontal = Side))
  Column(Modifier.fillMaxWidth().padding(horizontal = Side), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) { Preview(model, most) }
  Strip(model)
}

/** How far the films are, and the way to those that are ready. */
@Composable
internal fun FilmList(films: List<MadeFilm>, open: (Route) -> Unit, modifier: Modifier = Modifier) = Column(modifier, Arrangement.spacedBy(8.dp)) {
  val colors = MaterialTheme.colorScheme
  for (film in films) {
    val stage = film.stage
    Row(
      Modifier.fillMaxWidth().testTag("film-made").background(colors.surfaceContainerHighest, MaterialTheme.shapes.medium).padding(horizontal = 14.dp, vertical = 10.dp),
      Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
      Box(Modifier.size(28.dp), Alignment.Center) {
        when (stage) {
          MadeFilm.Stage.Making -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
          MadeFilm.Stage.Failed -> Icon(StatusIcons.Failed, null, tint = colors.error)
          is MadeFilm.Stage.Ready -> Icon(CreateIcons.Done, null, tint = colors.good)
        }
      }
      Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
        Text(film.title.ifEmpty { tr(S.film) }, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyLarge)
        val how = when (stage) {
          MadeFilm.Stage.Making -> S.film_making
          MadeFilm.Stage.Failed -> S.film_failed
          is MadeFilm.Stage.Ready -> null
        }
        if (how != null) Text(tr(how), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
      }
      if (stage is MadeFilm.Stage.Ready) SecondButton(tr(S.film_view), { open(Route.Asset(stage.video)) }, Modifier.testTag("film-view"), fill = false, small = true)
    }
  }
}

private fun clock(seconds: Int) = "%d:%02d".format(Locale.ROOT, seconds / 60, seconds % 60)

@Composable
private fun Preview(model: FilmModel, most: Dp) {
  val film = model.film
  val size = model.shape.size
  val shape = MaterialTheme.shapes.medium
  val source = remember { MutableInteractionSource() }
  val bar = MaterialTheme.colorScheme.primary
  val label = tr(if (model.isPlaying) S.pause else S.play)
  Box(
    Modifier.heightIn(max = most).aspectRatio((size.width / size.height).toFloat()).testTag("film-play").focusRing(source, shape).clip(shape)
      .clickable(source, null, role = Role.Button) { if (model.isPlaying) model.stop() else model.play() }.semantics { contentDescription = label },
  ) {
    Pictures(model, film)
    Canvas(Modifier.fillMaxSize()) {
      val line = Size(this.size.width, 4.dp.toPx())
      val place = Offset(0f, this.size.height - line.height)
      drawRect(OnPhoto.content, place, line, alpha = .3f)
      drawRect(bar, place, line.copy(width = line.width * (model.time / film.length).toFloat().coerceAtMost(1f)))
    }
    Box(Modifier.align(Alignment.BottomStart).padding(12.dp).size(48.dp).alpha(if (model.isPlaying) .4f else 1f).background(OnPhoto.scrim, CircleShape), Alignment.Center) {
      Icon(if (model.isPlaying) CreateIcons.Pause else CreateIcons.Play, null, tint = OnPhoto.content)
    }
  }
  val at by remember(model) { derivedStateOf { model.time.roundToInt() } }
  Text(
    // The time that passed comes first in every language: isolated from right-to-left text.
    "\u2066${clock(at)} / ${clock(film.length.roundToInt())}\u2069", Modifier.testTag("film-time"), color = MaterialTheme.colorScheme.onSurfaceVariant,
    style = MaterialTheme.typography.bodyMedium,
  )
}

/** A video lies on its still picture, and under the next photo that fades in over it. */
@Composable
private fun Pictures(model: FilmModel, film: Film) {
  val clips = model.clips
  if (clips.isEmpty()) return Drawn(model, film, emptySet(), FilmDrawing.Layer.entries, 0f)
  val still = clips.map { it.index }.toSet()
  Box(Modifier.fillMaxSize()) {
    Drawn(model, film, still, listOf(FilmDrawing.Layer.Lower), 0f)
    Drawn(model, film, still, listOf(FilmDrawing.Layer.Upper), 2f)
    Drawn(model, film, still, listOf(FilmDrawing.Layer.Over), 4f)
    for (clip in clips) {
      val player = model.playing.players[clip.id]
      if (player != null) key(player) { Playing(model, film, clip, player) }
    }
  }
}

@Composable
private fun Drawn(model: FilmModel, film: Film, still: Set<Int>, layers: List<FilmDrawing.Layer>, height: Float) = Canvas(Modifier.fillMaxSize().zIndex(height)) {
  val title = if (model.glimpse == null) model.titlePicture else null
  drawIntoCanvas { canvas ->
    FilmDrawing.draw(canvas.nativeCanvas, film, model.chosen.map { model.frames[it] }, title, model.shown, size.width, size.height, still, layers)
  }
}

/** Also there before it is seen: a player draws nothing until it has a place for it. */
@Composable
private fun Playing(model: FilmModel, film: Film, clip: FilmClip, player: FilmPlayer) {
  val isUnder by remember(model, film, clip) { derivedStateOf { film.shots(model.shown).first().index == clip.index } }
  val photo = clip.photo.size
  val isWhole = !Film.fills(model.shape.size, photo)
  AndroidView(
    { context -> TextureView(context).also(player::showIn) },
    Modifier.fillMaxSize().zIndex(if (isUnder) 1f else 3f)
      .graphicsLayer { alpha = if (clip.id in model.playing.ready) film.shots(model.shown).firstOrNull { it.index == clip.index }?.opacity?.toFloat() ?: 0f else 0f }
      .layout { measurable, constraints ->
        // As its still picture lies there: it fills the frame, or all of it is seen.
        val across = constraints.maxWidth / photo.width
        val down = constraints.maxHeight / photo.height
        val scale = if (isWhole) min(across, down) else max(across, down)
        val placed = measurable.measure(Constraints.fixed((photo.width * scale).roundToInt(), (photo.height * scale).roundToInt()))
        layout(constraints.maxWidth, constraints.maxHeight) { placed.place((constraints.maxWidth - placed.width) / 2, (constraints.maxHeight - placed.height) / 2) }
      }.clearAndSetSemantics { },
  )
}

/** The photos there are. A tap takes one out of the film, or back to where it was. */
@Composable
private fun Strip(model: FilmModel) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
  val count = model.chosen.size
  val takesVideos by model.shelf.takesVideos.collectAsStateWithLifecycle()
  Text(
    if (count < Film.MIN_PHOTOS) tr(tooFew(takesVideos)) else tr(if (takesVideos) S.film_items_count else S.film_count, "count" to count, "total" to Film.MAX_PHOTOS),
    Modifier.padding(horizontal = Side).testTag("film-count"), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
  )
  if (model.isTooLong) Problem(tr(S.film_too_long), Modifier.padding(horizontal = Side).testTag("film-too-long"))
  LazyRow(Modifier.fillMaxWidth().testTag("film-choices"), contentPadding = PaddingValues(horizontal = Side), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    itemsIndexed(model.photos, { _, photo -> photo.id.toString() }) { index, photo ->
      val isChosen = photo.id in model.chosen
      LaunchedEffect(model, photo.id) { model.loadSmall(photo) }
      StripPicture(model.small[photo.id], index, "film-choice-$index", isChosen, isEnabled = true, if (isChosen) 1f else .5f, isVideo = photo.seconds != null) { model.toggle(photo.id) }
    }
  }
}

/** What to say where there are not enough for a film. */
fun tooFew(takesVideos: Boolean): StringKey = if (takesVideos) S.film_items_too_few else S.film_too_few

/** Title, music, the videos, pace and shape. */
@Composable
private fun Design(model: FilmModel) {
  OutlinedTextField(
    model.title, model::titleTo, Modifier.fillMaxWidth().padding(horizontal = Side).testTag("film-title"), label = { Text(tr(S.collage_title)) }, singleLine = true,
    keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
  )
  Part(S.recap_music) { Song(model) }
  val clips = model.clips
  if (clips.isNotEmpty()) {
    Part(S.videos) {
      SwitchRow(null, tr(S.film_clip_sound), tr(S.film_clip_sound_hint), model.isHeard, "film-clip-sound", onChange = model::heardTo)
      for (clip in clips) key(clip.id) { ClipRow(model, clip) }
    }
  }
  Part(S.film_pace) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().testTag("film-pace")) {
      val paces = Film.Pace.entries
      paces.forEachIndexed { index, pace ->
        val shape = SegmentedButtonDefaults.itemShape(index, paces.size)
        SegmentedButton(model.pace == pace, { model.paceTo(pace) }, shape, Modifier.testTag("film-pace-${pace.name}"), icon = {}) { Text(tr(nameOf(pace))) }
      }
    }
  }
  Choices(S.collage_shape) {
    for (shape in Film.Shape.entries) {
      val (name, sides) = wordsOf(shape)
      Chip(model.shape == shape, tr(name), "film-shape-${shape.id}", { model.shapeTo(shape) }) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Box(Modifier.size(24.dp), Alignment.Center) {
            val ratio = (shape.size.width / shape.size.height).toFloat()
            Box(Modifier.aspectRatio(ratio, matchHeightConstraintsFirst = ratio < 1).border(2.dp, MaterialTheme.colorScheme.onSurface, MaterialTheme.shapes.extraSmall))
          }
          Text(sides, style = MaterialTheme.typography.labelSmall)
        }
      }
    }
  }
  Text(tr(S.film_hint), Modifier.padding(horizontal = Side), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun Part(title: StringKey, content: @Composable () -> Unit) = Column(Modifier.fillMaxWidth().padding(horizontal = Side), Arrangement.spacedBy(8.dp)) {
  Text(tr(title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
  content()
}

@Composable
private fun Song(model: FilmModel) {
  val colors = MaterialTheme.colorScheme
  val shape = MaterialTheme.shapes.medium
  val source = remember { MutableInteractionSource() }
  var isChoosing by remember { mutableStateOf(false) }
  fun choose(on: Boolean) {
    isChoosing = on
    model.chooseMusic(on)
  }
  val song = model.music.chosen
  Row(
    Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("film-music").focusRing(source, shape).clip(shape).background(colors.surfaceContainerHighest)
      .clickable(role = Role.Button) { choose(true) }.padding(horizontal = 14.dp, vertical = 12.dp),
    Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
  ) {
    Icon(if (song == null) Icons.NoMusic else Icons.Music, null, tint = colors.primary)
    val name = when (song) {
      null -> tr(S.recap_music_none)
      is OwnSong -> song.name
      is RecapTrack -> song.words().first
    }
    Text(name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
    Icon(Icons.ArrowDropDown, null, tint = colors.onSurfaceVariant)
  }
  if (isChoosing) RecapMusicSheet(model.music, tr(S.film_music_none_mood)) { choose(false) }
}

/** Which part of one video is in the film. */
@Composable
private fun ClipRow(model: FilmModel, clip: FilmClip) {
  val part = clip.part
  val hold = model.film.hold
  val number = model.photos.indexOf(clip.photo)
  val name = tr(S.collage_photo_number, "number" to number + 1)
  LaunchedEffect(model, clip.id) { model.loadSmall(clip.photo) }
  Row(
    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.shapes.medium).padding(10.dp), Arrangement.spacedBy(12.dp),
    Alignment.CenterVertically,
  ) {
    FadedPicture(model.small[clip.id], Modifier.size(64.dp).clip(MaterialTheme.shapes.small).semantics { contentDescription = name })
    Column(Modifier.weight(1f)) {
      if (part.room > 0) {
        val start = tr(S.film_clip_start, "time" to clock(part.start.roundToInt()))
        Text(start, Modifier.clearAndSetSemantics { }, style = MaterialTheme.typography.bodyMedium)
        Slider(
          part.start.toFloat(), { model.clipTo(clip.id, Film.ClipChoice(it.toDouble().coerceIn(0.0, part.room), part.holds)) },
          Modifier.testTag("film-clip-start-${clip.index}").semantics {
            contentDescription = name
            stateDescription = start
          },
          valueRange = 0f..part.room.toFloat(),
        )
      }
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        fun holds(count: Int) = model.clipTo(clip.id, Film.ClipChoice(part.start, count))
        Text(
          tr(S.film_clip_seconds, "seconds" to (part.holds * hold).roundToInt()), Modifier.weight(1f).testTag("film-clip-seconds-${clip.index}"),
          style = MaterialTheme.typography.bodyMedium,
        )
        RoundButton(StatusIcons.Remove, tr(S.film_clip_shorter), "film-clip-shorter-${clip.index}", enabled = part.holds > 1) { holds(part.holds - 1) }
        val most = Film.Clip.most(clip.photo.seconds ?: 0.0, hold)
        RoundButton(Icons.Add, tr(S.film_clip_longer), "film-clip-longer-${clip.index}", enabled = part.holds < most) { holds(part.holds + 1) }
      }
    }
  }
}

private fun nameOf(pace: Film.Pace): StringKey = when (pace) {
  Film.Pace.Quick -> S.film_pace_quick
  Film.Pace.Easy -> S.film_pace_easy
  Film.Pace.Slow -> S.film_pace_slow
}

private fun wordsOf(shape: Film.Shape): Pair<StringKey, String> = when (shape) {
  Film.Shape.Landscape -> S.film_shape_landscape to "16:9"
  Film.Shape.Square -> S.film_shape_square to "1:1"
  Film.Shape.Portrait -> S.film_shape_portrait to "9:16"
}
