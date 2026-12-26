package de.opennoodle.gallery.feature.memories

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import de.opennoodle.gallery.core.api.Recap
import de.opennoodle.gallery.core.api.RecapPage
import de.opennoodle.gallery.core.api.RecapPerson
import de.opennoodle.gallery.core.api.RecapPhoto
import de.opennoodle.gallery.core.api.RecapPlace
import de.opennoodle.gallery.ui.design.components.Face
import de.opennoodle.gallery.ui.design.components.FacePicture
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.max

/** The colours of the pages, which are the web's: the same in light and dark. */
internal object RecapInk {
  // design: a recap is a poster, not a screen, and has the web's colours
  private fun ink(rgb: Int) = Color(0xFF000000.toInt() or rgb)

  val red = ink(0xEB5440)
  val yellow = ink(0xF6C945)
  val night = ink(0x12324A)
  val land = ink(0x2B5876)
  val hour = ink(0xD8D3EE)
  private val cream = ink(0xF3EEE3)
  private val green = ink(0x2F7F69)
  private val blue = ink(0x274B92)
  private val plum = ink(0x8A3F6D)
  private val purple = ink(0x3D2A66)
  private val dark = ink(0x111214)
  private val onLight = ink(0x1D1A14)

  fun paper(page: RecapPage): Color = when (page) {
    RecapPage.Cover, RecapPage.Poster, RecapPage.Records -> red
    RecapPage.Count -> yellow
    RecapPage.Days, RecapPage.Cameras -> cream
    RecapPage.Map -> night
    RecapPage.NewPlaces, RecapPage.ReturnedPlaces -> green
    RecapPage.People, RecapPage.Pets -> blue
    RecapPage.NewPeople -> plum
    RecapPage.Hours -> purple
    else -> dark
  }

  fun isLight(page: RecapPage) = page == RecapPage.Count || page == RecapPage.Days || page == RecapPage.Cameras
  fun ink(page: RecapPage): Color = if (isLight(page)) onLight else Color.White
}

/** What a page draws with. [zoom]: how large its photo is now, which grows a little while it is seen. */
private class Paper(val recap: Recap, val words: RecapWords, val pictures: MemoryPictures, val ports: RecapPorts, val zoom: () -> Float) {
  val isYear = recap.year != null
}

/** One page of a recap: a big thing to look at, and little to read. */
@Composable
internal fun RecapPageView(recap: Recap, page: RecapPage, words: RecapWords, pictures: MemoryPictures, ports: RecapPorts, modifier: Modifier = Modifier, zoom: () -> Float = { 1f }) {
  val paper = Paper(recap, words, pictures, ports, zoom)
  val density = LocalDensity.current
  CompositionLocalProvider(
    LocalContentColor provides RecapInk.ink(page),
    // Pages are drawn, not scrolled: past this size a headline would push the rest out.
    LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(LARGEST_FONT)),
  ) {
    Box(modifier.fillMaxSize().clipToBounds().background(RecapInk.paper(page))) {
      when (page) {
        RecapPage.Cover -> Cover(paper)
        RecapPage.Count -> Count(paper)
        RecapPage.First -> recap.firstPhoto?.let { Full(paper, it, tr(S.recap_first), words.day(it.day)) }
        RecapPage.Days -> Days(paper)
        RecapPage.BusiestDay -> recap.busiestDay?.let { day ->
          day.photo?.let { Full(paper, it, tr(S.recap_busiest_day), words.day(day.day), words.joined(words.photos(day.count), day.city)) }
        }
        RecapPage.Map -> Travels(paper)
        RecapPage.Furthest -> recap.furthest?.let { place ->
          val far = place.kilometers?.let { tr(S.recap_from_home, "distance" to words.distance(it)) }
          place.photo?.let { Full(paper, it, tr(S.recap_furthest), listOfNotNull(place.city, place.country).joinToString(", "), words.joined(words.photos(place.count), far)) }
        }
        RecapPage.NewPlaces -> Places(paper, recap.newPlaces, tr(S.recap_new_places), tr(S.recap_new_places_count, "count" to recap.newPlaceCount)) { month(words, it.firstDay?.monthValue) }
        RecapPage.ReturnedPlaces -> Places(paper, recap.returnedPlaces, tr(S.recap_returned_places), null) { tr(S.recap_years, "count" to it.years.size) }
        RecapPage.People -> People(paper, recap.people, tr(S.recap_people), null, isOne = paper.isYear) { words.photos(it.count) }
        RecapPage.Pets -> People(paper, recap.pets, tr(S.recap_pets), null) { words.photos(it.count) }
        RecapPage.NewPeople -> People(paper, recap.newPeople, tr(S.recap_new_people), tr(S.recap_new_people_count, "count" to recap.newPeopleCount)) { month(words, it.firstDay?.monthValue) }
        RecapPage.Pair -> recap.pair?.let { pair ->
          pair.photo?.let {
            Full(
              paper, it, tr(S.recap_pair), tr(S.memory_people_together_title, "nameA" to pair.first.name, "nameB" to pair.second.name), tr(S.recap_together, "count" to pair.count),
            )
          }
        }
        RecapPage.Group -> recap.biggestGroup?.let { Full(paper, it.photo, tr(S.recap_group), tr(S.recap_people_count, "count" to it.people), words.day(it.photo.day)) }
        RecapPage.Hours -> Hours(paper)
        RecapPage.Records -> Records(paper)
        RecapPage.Cameras -> Cameras(paper)
        RecapPage.Milestones -> Milestones(paper)
        RecapPage.Ends -> Ends(paper)
        RecapPage.Periods -> Periods(paper)
        RecapPage.Colors -> Colors(paper)
        RecapPage.Poster -> Poster(paper)
      }
    }
  }
}

private fun month(words: RecapWords, month: Int?) = month?.let { words.month(it) }.orEmpty()

// Parts

/** Clear of the marks and buttons at the top, and of the bottom. */
@Composable
private fun Words(content: @Composable ColumnScope.() -> Unit) {
  BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
    Column(Modifier.fillMaxSize().padding(start = 24.dp, top = 72.dp, end = 24.dp, bottom = if (maxHeight < LOW) 24.dp else 72.dp), content = content)
  }
}

@Composable
private fun Heading(text: String, modifier: Modifier = Modifier) =
  Text(text, modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)

/** As large as fits, down to half of [size]. */
@Composable
private fun Big(text: String, modifier: Modifier = Modifier, size: Int = 48, lines: Int = 3, align: TextAlign = TextAlign.Start) {
  // design: a headline of a poster, larger than any screen's
  val style = TextStyle(fontSize = size.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-.03).em, lineHeight = 1.08.em)
  Text(
    text, modifier, textAlign = align, style = MaterialTheme.typography.displayLarge.merge(style), maxLines = lines, overflow = TextOverflow.Ellipsis,
    autoSize = TextAutoSize.StepBased(style.fontSize * .5f, style.fontSize, 1.sp),
  )
}

@Composable
private fun Note(text: String, modifier: Modifier = Modifier) = Text(text, modifier, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)

/** As many of [count] rows as there is room for. */
@Composable
private fun ColumnScope.Rows(count: Int, height: Dp, gap: Dp, row: @Composable (Int) -> Unit) {
  BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
    val fits = ((maxHeight + gap) / (height + gap)).toInt().coerceIn(minOf(1, count), count)
    Column(verticalArrangement = Arrangement.spacedBy(gap)) { repeat(fits) { row(it) } }
  }
}

@Composable
private fun Full(paper: Paper, photo: RecapPhoto, heading: String, title: String, text: String = "") {
  RecapPicture(
    photo, paper.pictures,
    Modifier.fillMaxSize().graphicsLayer {
      scaleX = paper.zoom()
      scaleY = scaleX
    },
    isLarge = true,
  )
  Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(.5f), .4f to Color.Transparent, 1f to Color.Black.copy(.75f))))
  Words {
    Heading(heading)
    Spacer(Modifier.weight(1f))
    Column(Modifier.arrives()) {
      Big(title)
      if (text.isNotEmpty()) Note(text, Modifier.padding(top = 12.dp))
    }
  }
}

// Pages

@Composable
private fun Cover(paper: Paper) {
  BoxWithConstraints(Modifier.fillMaxSize()) {
    val side = min(maxWidth * .56f, maxHeight * .45f)
    for ((k, photo) in paper.recap.spread(COVERS.size).withIndex()) {
      val (x, y, turn) = COVERS[k]
      RecapPicture(
        photo, paper.pictures,
        Modifier.offset(maxWidth * x - side / 2, maxHeight * y - side / 2).size(side).arrives(k * 140, (-40).dp).graphicsLayer { rotationZ = turn }
          .shadow(9.dp, MaterialTheme.shapes.medium).clip(MaterialTheme.shapes.medium),
        isLarge = true,
      )
    }
  }
  Words {
    Spacer(Modifier.weight(1f))
    Big(paper.words.title(), size = 60)
    if (!paper.isYear) paper.recap.firstPhoto?.let { Note(tr(S.recap_since, "date" to paper.words.day(it.day)), Modifier.padding(top = 12.dp)) }
  }
}

@Composable
private fun Count(paper: Paper) = Words {
  val recap = paper.recap
  val busiest = recap.periods.map { it.count }.indexOfMost()
  Big(paper.words.number(recap.count), size = 72, lines = 1)
  Heading(tr(S.recap_count, "count" to recap.count))
  busiest?.let { Heading(tr(S.recap_busiest_period, "period" to paper.words.period(recap.periods[it].period))) }
  paper.words.change(recap)?.let { Heading(it) }
  Spacer(Modifier.height(24.dp))
  val most = max(1, recap.periods.maxOfOrNull { it.count } ?: 1)
  val every = if (paper.isYear) 1 else max(1, ceil(recap.periods.size / 6f).toInt())
  val ink = LocalContentColor.current
  Box(Modifier.weight(1f).fillMaxWidth().clearAndSetSemantics { }, Alignment.BottomCenter) {
    Row(Modifier.fillMaxWidth().heightIn(max = 300.dp), Arrangement.spacedBy(4.dp), Alignment.Bottom) {
      for ((k, period) in recap.periods.withIndex()) Column(Modifier.weight(1f).fillMaxHeight(), Arrangement.Bottom, Alignment.CenterHorizontally) {
        Box(Modifier.weight(1f).fillMaxWidth(), Alignment.BottomCenter) {
          Box(
            Modifier.fillMaxWidth().fillMaxHeight(period.count.toFloat() / most).grows(TransformOrigin(.5f, 1f), k * 40)
              .background(if (k == busiest) RecapInk.red else ink, RoundedCornerShape(topStart = CornerOfBar, topEnd = CornerOfBar)),
          )
        }
        val label = if (k % every != 0) "" else if (paper.isYear) paper.words.period(period.period, RecapWords.MonthWidth.Letter) else "’" + "${period.period}".takeLast(2)
        Text(label, Modifier.height(18.dp).wide(), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
      }
    }
  }
}

/** One dot is a day. */
@Composable
private fun Days(paper: Paper) = Words {
  val recap = paper.recap
  Heading(tr(S.recap_days, "count" to recap.dayCount))
  recap.longestStreak?.takeIf { it > 1 }?.let { Heading(tr(S.recap_streak, "count" to it)) }
  val dots = remember(recap) { recap.dots() }
  val ink = LocalContentColor.current
  val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  Canvas(Modifier.padding(vertical = 24.dp).weight(1f).fillMaxWidth()) {
    val across = 19
    val step = minOf(size.width / across, size.height / ceil(dots.size / across.toFloat()))
    for ((k, isTaken) in dots.withIndex()) {
      val x = (k % across + .36f) * step
      drawCircle(if (isTaken) ink else ink.copy(.12f), step * .36f, Offset(if (isRtl) size.width - x else x, (k / across + .36f) * step))
    }
  }
  Note(tr(S.recap_days_hint))
}

@Composable
private fun Travels(paper: Paper) {
  val said = paper.words.travels(paper.recap)
  Column(Modifier.fillMaxSize()) {
    PlacesOnMap(paper.recap, Modifier.weight(1f).fillMaxWidth())
    Spacer(Modifier.height(150.dp))
  }
  Words {
    Spacer(Modifier.weight(1f))
    Big(said.title)
    if (said.text.isNotEmpty()) Note(said.text, Modifier.padding(top = 12.dp))
  }
}

/** Every place, and a line from home to it. The first few have their names. */
@Composable
private fun PlacesOnMap(recap: Recap, modifier: Modifier) {
  val context = LocalContext.current
  var coasts by remember { mutableStateOf<List<DoubleArray>>(emptyList()) }
  LaunchedEffect(Unit) { coasts = withContext(Dispatchers.Default) { RecapMap.coasts(context) } }
  val texts = rememberTextMeasurer()
  val style = MaterialTheme.typography.labelLarge.copy(color = Color.White, fontWeight = FontWeight.Bold, shadow = Shadow(RecapInk.night, Offset.Zero, 6f))
  Box(
    modifier.drawWithCache {
      val map = RecapMap(listOfNotNull(recap.home) + recap.places, size, 60.dp.toPx())
      val land = map.land(coasts)
      val home = recap.home?.let(map::point)
      val away = recap.places.filterNot { it.isSamePlace(recap.home) }.map { it to map.point(it) }
      val ways = home?.let { from -> away.map { (_, at) -> RecapMap.way(from, at) } }.orEmpty()
      val line = Stroke(2.dp.toPx(), cap = StrokeCap.Round)
      val named = away.take(NAMED).mapNotNull { (place, at) -> place.city?.let { it to at } }
      val sides = RecapMap.labels(named.map { (city, at) -> city to at / density }, home?.let { it / density }, size.width / density)
      val names = named.zip(sides).mapNotNull { (place, side) ->
        if (side == null) return@mapNotNull null
        val (city, at) = place
        val text = texts.measure(city, style, maxLines = 1, softWrap = false)
        text to Offset(if (side == RecapMap.Label.Left) at.x - 9.dp.toPx() - text.size.width else at.x + 9.dp.toPx(), at.y - text.size.height / 2f)
      }
      onDrawBehind {
        drawPath(land, RecapInk.land)
        for (way in ways) drawPath(way, RecapInk.yellow, style = line)
        for ((_, at) in away) drawCircle(RecapInk.yellow, 4.5.dp.toPx(), at)
        for ((text, at) in names) drawText(text, topLeft = at)
        if (home != null) drawCircle(Color.White, 6.dp.toPx(), home)
      }
    },
  )
}

@Composable
private fun OneOf(k: Int, name: String, value: String, picture: @Composable () -> Unit) {
  Row(Modifier.fillMaxWidth().height(RowHeight).arrives(k * 90), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    picture()
    Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1)
  }
}

@Composable
private fun Places(paper: Paper, places: List<RecapPlace>, title: String, note: String?, value: @Composable (RecapPlace) -> String) = Words {
  Heading(title, Modifier.padding(bottom = 24.dp))
  val shown = places.filter { it.photo != null }.take(MOST_ROWS)
  Rows(shown.size, RowHeight, 16.dp) { k ->
    val place = shown[k]
    OneOf(k, place.city.orEmpty(), value(place)) { place.photo?.let { RecapPicture(it, paper.pictures, Modifier.size(RowHeight).clip(CircleShape)) } }
  }
  if (note != null) Note(note, Modifier.padding(top = 16.dp))
}

/** [isOne]: the first of them alone, as large as the page. */
@Composable
private fun People(paper: Paper, people: List<RecapPerson>, title: String, note: String?, isOne: Boolean = false, value: @Composable (RecapPerson) -> String) = Words {
  Heading(title, Modifier.padding(bottom = 24.dp))
  val top = people.firstOrNull() ?: return@Words
  if (isOne || people.size == 1) {
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) { FaceOf(top, min(maxWidth - 72.dp, maxHeight), paper.ports, Modifier.arrives(from = (-40).dp)) }
    Column(Modifier.fillMaxWidth().padding(top = 16.dp).arrives(), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
      Big(top.name, align = TextAlign.Center)
      Note(paper.words.joined(paper.words.photos(top.count), paper.words.days(top.days)))
    }
  } else {
    Rows(minOf(people.size, MOST_ROWS), RowHeight, 16.dp) { k -> OneOf(k, people[k].name, value(people[k])) { FaceOf(people[k], RowHeight, paper.ports) } }
    if (note != null) Note(note, Modifier.padding(top = 16.dp))
  }
}

@Composable
private fun FaceOf(person: RecapPerson, size: Dp, ports: RecapPorts, modifier: Modifier = Modifier) {
  val side = with(LocalDensity.current) { size.roundToPx() }
  Face(person.name, person.isPet, size, remember(person.id, side) { FacePicture(person.id, { null }) { ports.face(person.id, side)?.asImageBitmap() } }, modifier)
}

/** A clock of a whole day: the longer an hour's line, the more photos. */
@Composable
private fun Hours(paper: Paper) = Words {
  val hours = paper.recap.hours
  val busiest = hours.indexOfMost() ?: 0
  val most = max(1, hours.maxOrNull() ?: 1)
  Heading(tr(S.recap_hours))
  Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = 16.dp).clearAndSetSemantics { }, Alignment.Center) {
    Canvas(Modifier.aspectRatio(1f).fillMaxSize()) {
      val unit = size.minDimension / 220
      for ((hour, count) in hours.withIndex()) rotate(hour * 15f) {
        drawLine(
          if (hour == busiest) RecapInk.yellow else RecapInk.hour, center - Offset(0f, 46 * unit), center - Offset(0f, (52 + 50f * count / most) * unit), 8 * unit, StrokeCap.Round,
        )
      }
    }
    Text(paper.words.hour(busiest), Modifier.width(96.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold, maxLines = 1, textAlign = TextAlign.Center)
  }
  Note(tr(S.recap_hours_hint, "time" to paper.words.hour(busiest)))
}

@Composable
private fun Records(paper: Paper) = Words {
  val records = paper.words.records(paper.recap)
  Big(tr(S.recap_records), Modifier.padding(bottom = 32.dp), lines = 1)
  Rows(records.size, 84.dp, 16.dp) { k ->
    Column(Modifier.heightIn(min = 84.dp).arrives(k * 120)) {
      Big(records[k].title, size = 36, lines = 1)
      Note(records[k].text)
    }
  }
}

@Composable
private fun Cameras(paper: Paper) = Words {
  val cameras = paper.recap.cameras.take(MOST_ROWS)
  val most = max(1, cameras.maxOfOrNull { it.count } ?: 1)
  val ink = LocalContentColor.current
  Heading(tr(S.recap_cameras), Modifier.padding(bottom = 32.dp))
  Rows(cameras.size, 56.dp, 20.dp) { k ->
    Column(Modifier.height(56.dp), Arrangement.spacedBy(8.dp)) {
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(cameras[k].name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(paper.words.number(cameras[k].count), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
      }
      Box(
        Modifier.fillMaxWidth((cameras[k].count.toFloat() / most).coerceAtLeast(.05f)).height(16.dp).grows(TransformOrigin(if (LocalLayoutDirection.current == LayoutDirection.Rtl) 1f else 0f, .5f), k * 80)
          .background(if (k == 0) RecapInk.red else ink, CircleShape),
      )
    }
  }
}

@Composable
private fun Strip(paper: Paper, photo: RecapPhoto, title: String?, text: String, k: Int, modifier: Modifier) {
  Box(modifier.fillMaxWidth().arrives(k * 120).clip(MaterialTheme.shapes.medium)) {
    RecapPicture(photo, paper.pictures, Modifier.fillMaxSize(), isLarge = true)
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(.2f to Color.Transparent, 1f to Color.Black.copy(.65f))))
    Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 16.dp, vertical = 10.dp)) {
      if (title != null) Big(title, size = 28, lines = 1)
      Note(text)
    }
  }
}

@Composable
private fun Milestones(paper: Paper) = Words {
  Big(tr(S.recap_milestones), Modifier.padding(bottom = 24.dp), lines = 1)
  val all = paper.recap.milestones
  BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
    // The last ones, as many as can be read.
    val shown = all.takeLast(((maxHeight + 12.dp) / 100.dp).toInt().coerceIn(1, 5))
    Column(Modifier.fillMaxSize(), Arrangement.spacedBy(12.dp)) {
      for ((k, one) in shown.withIndex()) Strip(paper, one.photo, tr(S.recap_milestone, "number" to paper.words.number(one.number)), paper.words.day(one.photo.day), k, Modifier.weight(1f))
    }
  }
}

@Composable
private fun Ends(paper: Paper) = Words {
  Heading(tr(S.recap_ends), Modifier.padding(bottom = 24.dp))
  Column(Modifier.weight(1f), Arrangement.spacedBy(12.dp)) {
    for ((k, photo) in listOfNotNull(paper.recap.firstPhoto, paper.recap.lastPhoto).withIndex()) Strip(paper, photo, null, paper.words.day(photo.day), k, Modifier.weight(1f))
  }
}

/** A photo of every month, or of every year. */
@Composable
private fun Periods(paper: Paper) = Words {
  Heading(tr(if (paper.isYear) S.recap_periods_year else S.recap_periods_all_time), Modifier.padding(bottom = 24.dp))
  val all = paper.recap.periods.takeLast(28)
  BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
    val across = if (maxHeight < 320.dp) 7 else if (all.size > 12) 4 else 3
    Column(Modifier.fillMaxSize(), Arrangement.spacedBy(8.dp)) {
      for ((line, some) in all.chunked(across).withIndex()) Row(Modifier.weight(1f), Arrangement.spacedBy(8.dp)) {
        for ((k, period) in some.withIndex()) {
          Box(Modifier.weight(1f).fillMaxHeight().arrives((line * across + k) * 40).clip(MaterialTheme.shapes.small).background(Color.White.copy(.1f))) {
            period.photo?.let { RecapPicture(it, paper.pictures, Modifier.fillMaxSize()) }
            Text(
              paper.words.period(period.period, RecapWords.MonthWidth.Short), Modifier.align(Alignment.BottomStart).padding(6.dp),
              style = MaterialTheme.typography.labelMedium.copy(shadow = Shadow(Color.Black.copy(.7f), Offset.Zero, 6f)), fontWeight = FontWeight.Bold, maxLines = 1,
            )
          }
        }
        repeat(across - some.size) { Spacer(Modifier.weight(1f)) }
      }
    }
  }
}

@Composable
private fun Colors(paper: Paper) {
  val colors = paper.recap.colors
  Row(Modifier.fillMaxSize().clearAndSetSemantics { }, verticalAlignment = Alignment.Bottom) {
    for ((k, rgb) in colors.withIndex()) {
      // design: the colours of the photos
      Box(Modifier.weight(1f).fillMaxHeight((58 + k * 29 % 42) / 150f).grows(TransformOrigin(.5f, 1f), k * 60).background(Color(0xFF shl 24 or rgb)))
    }
  }
  Words { Big(tr(S.recap_colors)) }
}

@Composable
private fun Poster(paper: Paper) {
  val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val poster = remember(paper.recap, paper.words, isRtl) { RecapPoster(paper.recap, paper.words, isRtl) }
  val found = remember(poster) { mutableStateMapOf<RecapPhoto, Bitmap>() }
  LaunchedEffect(poster) { for (photo in poster.photos) paper.pictures.loadFull(photo.details, 720)?.let { found[photo] = it } }
  BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(start = 24.dp, top = 60.dp, end = 24.dp, bottom = 76.dp), Alignment.Center) {
    val width = min(maxWidth, maxHeight * (RecapPoster.WIDTH / RecapPoster.HEIGHT))
    val shape = RoundedCornerShape(width * (RecapPoster.CORNER / RecapPoster.WIDTH))
    val said = "${paper.words.title()}, ${paper.words.photos(paper.recap.count)}"
    Canvas(
      Modifier.size(width, width * (RecapPoster.HEIGHT / RecapPoster.WIDTH)).semantics { contentDescription = said }.arrives(from = (-40).dp).graphicsLayer { rotationZ = 2f }.shadow(16.dp, shape),
    ) { drawIntoCanvas { poster.draw(it.nativeCanvas, size.width, RecapPoster.CORNER, found::get, paper.pictures::colorOf) } }
  }
}

// How things come in

/** From a little below, or above, once the page is there. */
@Composable
private fun Modifier.arrives(after: Int = 0, from: Dp = 24.dp): Modifier {
  val there = there(after)
  return graphicsLayer {
    alpha = there.value.coerceIn(0f, 1f)
    translationY = (1 - there.value) * from.toPx()
  }
}

@Composable
private fun Modifier.grows(from: TransformOrigin, after: Int): Modifier {
  val there = there(after)
  return graphicsLayer {
    transformOrigin = from
    if (from.pivotFractionX == .5f) scaleY = there.value else scaleX = there.value
  }
}

@Composable
private fun there(after: Int): Animatable<Float, *> {
  val policy = LocalMotionPolicy.current
  val there = remember { Animatable(if (policy.reduced) 1f else 0f) }
  LaunchedEffect(Unit) {
    delay(after.toLong())
    there.animateTo(1f, policy.movement(Spring.Gentle))
  }
  return there
}

/** As wide as it is, in the middle of its place, however narrow that is. */
private fun Modifier.wide() = wrapContentWidth(unbounded = true)

private const val LARGEST_FONT = 1.3f
private const val NAMED = 5
private const val MOST_ROWS = 6
private val LOW = 480.dp
private val RowHeight = 56.dp
private val CornerOfBar = 6.dp

/** Where the middles are, as shares of the page, and how they lean. */
private val COVERS = listOf(Triple(.22f, .22f, -6f), Triple(.78f, .28f, 5f), Triple(.32f, .46f, 4f), Triple(.76f, .55f, -4f))
