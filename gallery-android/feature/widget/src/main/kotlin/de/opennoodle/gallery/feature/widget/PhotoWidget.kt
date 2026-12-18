package de.opennoodle.gallery.feature.widget

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.CircularProgressIndicator
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.color.ColorProviders
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.semantics
import androidx.glance.semantics.testTag
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.ui.design.components.avatarColor
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** One photo, filling the widget, and on its larger sizes what it is from. What it shows is in the [WidgetStore]: nothing of it is kept by Glance. */
sealed class PhotoWidget(val kind: WidgetKind) : GlanceAppWidget() {
  override val stateDefinition: GlanceStateDefinition<*>? = null

  /** A layout for each size it has, held either way: the bitmap of a photo is decoded once and sent once for all of them. */
  override val sizeMode: SizeMode = SizeMode.Exact

  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val widgets = try {
      (context.applicationContext as WidgetHost).widgets()
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      // The app does not start: it says why when it is opened.
      null
    }
    val widgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
    val first = widgets?.let { it.view(widgetId).pictures(it.store) }
    provideContent {
      if (widgets == null) {
        val launch = remember { context.packageManager.getLaunchIntentForPackage(context.packageName) }
        GlanceTheme { WidgetFrame(launch?.let { actionStartActivity(it) }) { Message(null, null) } }
        return@provideContent
      }
      val views = remember { combine(widgets.session, widgets.store.state) { session, all -> widgetView(session, all[widgetId] ?: StoredWidget()) }.distinctUntilChanged() }
      val view by views.collectAsState(widgets.view(widgetId))
      val theme by widgets.theme.collectAsState()
      // The one before stays until the next is read.
      val pictures by produceState(first ?: Pictures(), view) { value = view.pictures(widgets.store) }
      val colors = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) GlanceTheme.colors else remember(theme.preset) { widgetColors(theme.preset) }
      WidgetContent(
        view, pictures.photo, widgets.strings(), colors, actionStartActivity(intent(widgets, view.route())), pictures.memories,
        link = { route -> actionStartActivity(intent(widgets, route)) },
        controls = if (kind == WidgetKind.Random) ::frameControl else null,
      )
    }
  }

  private fun intent(widgets: Widgets, route: Route?): Intent = widgets.open(route?.let(::linkTo))

  /** A photo's bitmap, and its memories' in their order. */
  private class Pictures(val photo: Bitmap? = null, val memories: List<Bitmap?> = emptyList())

  private suspend fun WidgetView.pictures(store: WidgetStore): Pictures = when (this) {
    is WidgetView.Photo -> withContext(Dispatchers.IO) { Pictures(read(store.picture(photo)), photo.memories.map { memory -> store.picture(memory)?.let(::read) }) }
    is WidgetView.Without, WidgetView.SignIn -> Pictures()
  }

  private fun read(file: File): Bitmap? = BitmapFactory.decodeFile(file.path)
}

class RandomWidget : PhotoWidget(WidgetKind.Random)

class MemoriesWidget : PhotoWidget(WidgetKind.Memories)

internal fun widgetOf(kind: WidgetKind): GlanceAppWidget = when (kind) {
  WidgetKind.Random -> RandomWidget()
  WidgetKind.Memories -> MemoriesWidget()
  WidgetKind.Pulse -> PulseWidget()
  WidgetKind.Backup -> BackupWidget()
  WidgetKind.Mosaic -> MosaicWidget()
  WidgetKind.Person -> PersonWidget()
  WidgetKind.Birthdays -> BirthdaysWidget()
  WidgetKind.Quick -> QuickWidget()
  WidgetKind.Cleanup -> CleanupWidget()
}

/** What a photo frame's button runs. */
internal fun frameControl(step: WidgetStep): Action = actionRunCallback<FrameControl>(actionParametersOf(FrameControl.STEP to step.name))

/** A photo frame's previous, shuffle and next: the state moves for every frame alike, and this one shows its photo. */
class FrameControl : ActionCallback {
  override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
    val step = parameters[STEP]?.let { name -> WidgetStep.entries.firstOrNull { it.name == name } } ?: return
    val widgets = try {
      (context.applicationContext as WidgetHost).widgets()
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      return
    }
    widgets.step(GlanceAppWidgetManager(context).getAppWidgetId(glanceId), step)
  }

  companion object {
    val STEP = ActionParameters.Key<String>("step")
  }
}

/**
 * What a widget draws at the size it is drawn at ([LocalSize]): two cells by two a photo and its caption, four by two adds its badge
 * and whose it is, four by four a photo frame's buttons. A memory's photo lists the day's memories from four by two up. [memories]:
 * their pictures, in their order; [link]: a tap on one; [controls]: a photo frame's buttons, none for memories.
 */
@Composable
internal fun WidgetContent(
  view: WidgetView,
  bitmap: Bitmap?,
  strings: Strings,
  colors: ColorProviders,
  open: Action,
  memories: List<Bitmap?> = emptyList(),
  link: (Route) -> Action = { open },
  controls: ((WidgetStep) -> Action)? = null,
) {
  GlanceTheme(colors) {
    WidgetFrame(open) {
      when (view) {
        is WidgetView.Photo -> if (bitmap == null) Message(strings, NoPhoto.Loading) else Photo(view.photo, bitmap, strings, memories, link, controls)
        is WidgetView.Without -> Message(strings, view.reason, view.family)
        WidgetView.SignIn -> Message(strings, null)
      }
    }
  }
}

@Composable
internal fun WidgetFrame(open: Action?, content: @Composable () -> Unit) {
  Box(
    GlanceModifier.fillMaxSize().appWidgetBackground().background(GlanceTheme.colors.widgetBackground).systemCorners()
      .semantics { testTag = "widget" }.run { if (open == null) this else clickable(open) },
    Alignment.Center,
  ) { content() }
}

/** The family, as iOS names it, of the size drawn now. */
@Composable
internal fun drawnFamily(): String {
  val size = LocalSize.current
  return WidgetRefresher.familyOf(size.width.value.toInt(), size.height.value.toInt())
}

@Composable
private fun Photo(photo: ShownPhoto, bitmap: Bitmap, strings: Strings, memories: List<Bitmap?>, link: (Route) -> Action, controls: ((WidgetStep) -> Action)?) {
  val family = drawnFamily()
  val listed = photo.memory != null && photo.memories.isNotEmpty()
  when {
    listed && family == WidgetRefresher.MEDIUM -> MemoriesBeside(photo, bitmap, strings, memories, link)
    listed && family == WidgetRefresher.LARGE -> MemoriesUnder(photo, bitmap, strings, memories, link)
    photo.memory != null -> Frame(photo, bitmap, strings, family, null) { MemoryCaption(photo, strings, large = false) }
    else -> Frame(photo, bitmap, strings, family, controls.takeIf { family == WidgetRefresher.LARGE }) { FrameCaption(photo, strings, family != WidgetRefresher.SMALL) }
  }
}

/** The photo, its badge from medium up, its caption at the bottom start, and a large frame's buttons at the bottom end. */
@Composable
private fun Frame(photo: ShownPhoto, bitmap: Bitmap, strings: Strings, family: String, controls: ((WidgetStep) -> Action)?, caption: @Composable () -> Unit) {
  Picture(photo, bitmap, strings)
  Image(ImageProvider(R.drawable.widget_shade), null, GlanceModifier.fillMaxSize(), ContentScale.FillBounds)
  val badge = photo.source.takeIf { family != WidgetRefresher.SMALL }
  if (badge != null) Box(GlanceModifier.fillMaxSize().padding(10.dp), Alignment.TopStart) { Badge(badge, strings) }
  // Room for the buttons beside the caption.
  Box(GlanceModifier.fillMaxSize().padding(start = 12.dp, end = if (controls != null) 140.dp else 12.dp, bottom = 12.dp), Alignment.BottomStart) { caption() }
  if (controls != null) Box(GlanceModifier.fillMaxSize().padding(12.dp), Alignment.BottomEnd) { Controls(controls, strings) }
}

@Composable
private fun Picture(photo: ShownPhoto, bitmap: Bitmap, strings: Strings, modifier: GlanceModifier = GlanceModifier.fillMaxSize()) =
  Image(ImageProvider(bitmap), photo.description(strings), modifier.semantics { testTag = "photo" }, ContentScale.Crop)

/** Its first line large, the second small: a place and when, a collection's name and whose it is. */
@Composable
private fun CaptionLines(first: String?, second: String?, firstSize: Int = 13, tag: String = "title") {
  if (first == null && second == null) return
  Column {
    if (first != null) Text(first, GlanceModifier.semantics { testTag = tag }, TextStyle(ON_PHOTO, firstSize.sp, FontWeight.Medium), maxLines = 2)
    if (second != null) Text(second, GlanceModifier.semantics { testTag = "subtitle" }, TextStyle(ON_PHOTO_SOFT, 12.sp), maxLines = 1)
  }
}

@Composable
private fun FrameCaption(photo: ShownPhoto, strings: Strings, wide: Boolean) {
  val from = photo.ownerName?.takeIf { wide }?.let { strings.get(S.widget_from_owner, "name" to it) }
  when (val title = photo.title) {
    is PhotoTitle.Place -> {
      val month = title.takenOn?.let { monthOf(it, strings) }
      CaptionLines(title.place ?: month, listOfNotNull(month.takeIf { title.place != null }, from).joinToString(" · ").ifEmpty { null })
    }
    null -> Unit
    else -> CaptionLines(title.text(strings), from)
  }
}

@Composable
private fun MemoryCaption(photo: ShownPhoto, strings: Strings, large: Boolean) {
  val years = (photo.title as? PhotoTitle.YearsAgo)?.years
  val second = if (large) photo.count?.let { strings.get(S.timeline_overview_photo_count, "count" to it) } else photo.takenOn?.let { dayOf(it, strings) }
  CaptionLines(years?.let { strings.get(S.years_ago, "years" to it) }, second, firstSize = if (large) 22 else 20)
}

/** Favorites with a heart, a Space with its colour, an album or a person by name. */
@Composable
private fun Badge(badge: ShownSource, strings: Strings) {
  Row(
    GlanceModifier.background(BADGE).cornerRadius(999.dp).padding(horizontal = 9.dp, vertical = 4.dp).semantics { testTag = "badge" },
    verticalAlignment = Alignment.CenterVertically,
  ) {
    when {
      badge.kind == "favorites" -> Image(ImageProvider(R.drawable.widget_heart), null, GlanceModifier.size(13.dp), colorFilter = ColorFilter.tint(ON_PHOTO))
      badge.kind == "space" -> Box(GlanceModifier.size(8.dp).cornerRadius(4.dp).background(spaceColor(badge.color))) {}
      badge.kind == "memories" -> Image(ImageProvider(R.drawable.widget_spark), null, GlanceModifier.size(13.dp), colorFilter = ColorFilter.tint(ON_PHOTO))
    }
    val name = if (badge.kind == "favorites") strings.get(S.favorites) else badge.name
    if (name != null) {
      if (badge.kind == "favorites" || badge.kind == "space" || badge.kind == "memories") Spacer(GlanceModifier.width(6.dp))
      Text(name, style = TextStyle(ON_PHOTO, 12.sp, FontWeight.Medium), maxLines = 1)
    }
  }
}

@Composable
private fun Controls(controls: (WidgetStep) -> Action, strings: Strings) {
  Row(verticalAlignment = Alignment.CenterVertically) {
    Control(R.drawable.widget_previous, strings.get(S.widget_previous_photo), controls(WidgetStep.Previous))
    Spacer(GlanceModifier.width(8.dp))
    Control(R.drawable.widget_shuffle, strings.get(S.widget_shuffle_photos), controls(WidgetStep.Shuffle))
    Spacer(GlanceModifier.width(8.dp))
    Control(R.drawable.widget_next, strings.get(S.widget_next_photo), controls(WidgetStep.Next))
  }
}

@Composable
private fun Control(icon: Int, label: String, action: Action) {
  Box(GlanceModifier.size(36.dp).cornerRadius(18.dp).background(BADGE).clickable(action).semantics { testTag = "control" }, Alignment.Center) {
    Image(ImageProvider(icon), label, GlanceModifier.size(20.dp), colorFilter = ColorFilter.tint(ON_PHOTO))
  }
}

/** Four cells by two: the photo with "On this day" at the start, and the day's memories beside it, each a tap of its own. */
@Composable
private fun MemoriesBeside(photo: ShownPhoto, bitmap: Bitmap, strings: Strings, memories: List<Bitmap?>, link: (Route) -> Action) {
  Row(GlanceModifier.fillMaxSize()) {
    Box(GlanceModifier.defaultWeight().fillMaxHeight()) {
      Picture(photo, bitmap, strings)
      Box(GlanceModifier.fillMaxSize().padding(10.dp), Alignment.TopStart) { Badge(ShownSource("memories", strings.get(S.widget_on_this_day)), strings) }
    }
    Column(GlanceModifier.defaultWeight().fillMaxHeight().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
      photo.memories.take(3).forEachIndexed { at, memory ->
        Row(
          GlanceModifier.fillMaxWidth().padding(vertical = 4.dp).clickable(link(Route.Memory(memory.memory))).semantics { testTag = "memory" },
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Thumb(memories.getOrNull(at), 34.dp, 34.dp)
          Spacer(GlanceModifier.width(8.dp))
          Column {
            Text(memory.yearsAgo?.let { strings.get(S.years_ago, "years" to it) } ?: strings.get(S.widget_on_this_day), style = TextStyle(GlanceTheme.colors.onSurface, 13.sp, FontWeight.Medium), maxLines = 1)
            val year = memory.takenOn?.let { LocalDate.ofEpochDay(it).year.toString() }
            val count = memory.count?.let { strings.get(S.timeline_overview_photo_count, "count" to it) }
            listOfNotNull(year, count).joinToString(" · ").takeIf { it.isNotEmpty() }?.let {
              Text(it, style = TextStyle(GlanceTheme.colors.onSurfaceVariant, 12.sp), maxLines = 1)
            }
          }
        }
      }
    }
  }
}

/** Four by four: the photo with how long ago and how many photos, and a strip of up to four years below, each a tap of its own. */
@Composable
private fun MemoriesUnder(photo: ShownPhoto, bitmap: Bitmap, strings: Strings, memories: List<Bitmap?>, link: (Route) -> Action) {
  Column(GlanceModifier.fillMaxSize()) {
    Box(GlanceModifier.fillMaxWidth().defaultWeight()) {
      Picture(photo, bitmap, strings)
      Image(ImageProvider(R.drawable.widget_shade), null, GlanceModifier.fillMaxSize(), ContentScale.FillBounds)
      Box(GlanceModifier.fillMaxSize().padding(12.dp), Alignment.BottomStart) { MemoryCaption(photo, strings, large = true) }
    }
    Row(GlanceModifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
      photo.memories.take(4).forEachIndexed { at, memory ->
        Column(
          GlanceModifier.defaultWeight().clickable(link(Route.Memory(memory.memory))).semantics { testTag = "memory" },
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          Thumb(memories.getOrNull(at), 66.dp, 72.dp)
          Spacer(GlanceModifier.height(5.dp))
          val year = memory.takenOn?.let { LocalDate.ofEpochDay(it).year.toString() } ?: memory.yearsAgo?.let { strings.get(S.years_ago, "years" to it) }.orEmpty()
          Text(year, style = TextStyle(GlanceTheme.colors.onSurfaceVariant, 12.sp, FontWeight.Medium), maxLines = 1)
        }
      }
    }
  }
}

@Composable
private fun Thumb(bitmap: Bitmap?, width: Dp, height: Dp) {
  val modifier = GlanceModifier.size(width, height).cornerRadius(8.dp)
  if (bitmap == null) Box(modifier.background(GlanceTheme.colors.surfaceVariant)) {}
  else Image(ImageProvider(bitmap), null, modifier, ContentScale.Crop)
}

/** [reason] null: sign in. Without [strings] the app did not start. [family]: of the collection a photo frame is set to. */
@Composable
private fun Message(strings: Strings?, reason: NoPhoto?, family: String? = null) {
  // In two cells by two there is room for the icon or for large type.
  val large = LocalContext.current.resources.configuration.fontScale > 1.3f
  Column(GlanceModifier.fillMaxSize().padding(if (large) 8.dp else 12.dp), Alignment.CenterVertically, Alignment.CenterHorizontally) {
    if (large && strings != null) Unit
    else if (reason == NoPhoto.Loading) CircularProgressIndicator(GlanceModifier.size(24.dp), GlanceTheme.colors.primary)
    else Image(ImageProvider(R.drawable.widget_photo), null, GlanceModifier.size(28.dp), colorFilter = ColorFilter.tint(GlanceTheme.colors.primary))
    if (strings == null) return@Column
    if (!large) Spacer(GlanceModifier.height(8.dp))
    Text(
      strings.get(
        when (reason) {
          null -> S.widget_sign_in
          NoPhoto.Loading -> S.loading
          NoPhoto.Unreachable -> S.widget_unreachable
          NoPhoto.Empty -> S.space_album_empty_title
          NoPhoto.AlbumEmpty -> when (family) {
            ShelfCollection.SPACE -> S.widget_space_empty
            ShelfCollection.PERSON -> S.widget_person_empty
            else -> S.widget_album_empty
          }
          NoPhoto.Missing -> when (family) {
            ShelfCollection.SPACE -> S.widget_space_missing
            ShelfCollection.PERSON -> S.widget_person_missing
            else -> S.widget_album_missing
          }
          NoPhoto.Waiting -> if (family == ShelfCollection.SPACE || family == ShelfCollection.PERSON) S.widget_photos_waiting else S.widget_album_waiting
          NoPhoto.Problem -> S.error_loading_image
        },
      ),
      GlanceModifier.semantics { testTag = "message" },
      TextStyle(GlanceTheme.colors.onSurface, if (large) 11.sp else 13.sp, textAlign = TextAlign.Center), maxLines = if (large) 3 else 4,
    )
  }
}

/** The launcher's, from Android 12 on. Before that it does not round widgets. */
@SuppressLint("InlinedApi")
internal fun GlanceModifier.systemCorners() =
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) cornerRadius(android.R.dimen.system_app_widget_background_radius) else this

internal fun PhotoTitle.text(strings: Strings): String = when (this) {
  PhotoTitle.Favorites -> strings.get(S.favorites)
  is PhotoTitle.Album -> name
  is PhotoTitle.YearsAgo -> strings.get(S.years_ago, "years" to years)
  is PhotoTitle.Place -> listOfNotNull(place, takenOn?.let { monthOf(it, strings) }).joinToString(" · ")
}

/** "May 2024", as the language says it. */
internal fun monthOf(day: Long, strings: Strings): String {
  val locale = strings.locale.locale
  return LocalDate.ofEpochDay(day).format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "MMMyyyy"), locale))
}

/** "15 Dec 2023", as the language says it. */
internal fun dayOf(day: Long, strings: Strings): String =
  LocalDate.ofEpochDay(day).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(strings.locale.locale))

/** A Space's colour as the server names it; blue for the rest. */
internal fun spaceColor(name: String?): ColorProvider = ColorProvider(name?.let(::avatarColor) ?: avatarColor("blue")!!)

internal fun ShownPhoto.description(strings: Strings): String = when (val day = takenOn) {
  null -> strings.get(S.image)
  else -> strings.get(
    S.image_alt_text_date, "isVideo" to "false",
    "date" to LocalDate.ofEpochDay(day).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(strings.locale.locale)),
  )
}

/** Legible over any photo. */
internal val ON_PHOTO = ColorProvider(OnPhoto.content)
internal val ON_PHOTO_SOFT = ColorProvider(OnPhoto.content.copy(alpha = .85f))
internal val BADGE = ColorProvider(OnPhoto.scrim.copy(alpha = .35f))
