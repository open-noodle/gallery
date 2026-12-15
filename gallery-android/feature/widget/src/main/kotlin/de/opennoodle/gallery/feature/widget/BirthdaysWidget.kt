package de.opennoodle.gallery.feature.widget

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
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
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.semantics.testTag
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Whose birthday is today or tomorrow, and on a quiet day who is next (`specs/2026-12-15-native-widgets-design.md`, "7. Birthdays"), from
 * the shelf alone. One layout per size, from one plan each; each face is decoded once for all of them. Drawn anew at local midnight.
 */
class BirthdaysWidget : GlanceAppWidget() {
  override val stateDefinition: GlanceStateDefinition<*>? = null

  override val sizeMode: SizeMode = SizeMode.Responsive(setOf(SMALL, SMALL_ROOMY, MEDIUM, LARGE))

  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val widgets = widgetsOf(context)
    val widgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
    provideContent {
      if (widgets == null) {
        val launch = remember { context.packageManager.getLaunchIntentForPackage(context.packageName) }
        GlanceTheme { WidgetFrame(launch?.let { actionStartActivity(it) }) { StatusMessageView(null, null) } }
        return@provideContent
      }
      val session by widgets.session.collectAsState()
      val stored by widgets.store.state.collectAsState()
      val contents by widgets.shelf.contents.collectAsState()
      val theme by widgets.theme.collectAsState()
      val account = (session as? SessionState.Active)?.session?.account
      // None chosen yet: everyone's.
      val source = account?.let { stored[widgetId]?.settings?.get(it.local)?.choice?.source }?.takeIf { it !is WidgetSource.All }
      val shown = if (account == null) ShelfContents.SignedOut else contents.of(account.local)
      val now = remember(shown) { System.currentTimeMillis() }
      val plans = remember(source, shown, now) { FAMILIES.associateWith { BirthdaysPlanner.plan(source, shown, it, now) } }
      val faces by produceState(emptyMap<String, Bitmap>(), plans) { value = birthdayFaces(plans) { row -> row.face?.let { widgets.face(row.source, it, FACE_DP) } } }
      val colors = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) GlanceTheme.colors else remember(theme.preset) { widgetColors(theme.preset) }
      BirthdaysContent(plans.getValue(drawnFamily()), widgets.strings(), colors, now, faces) { link -> actionStartActivity(widgets.open(link?.let(::schemed))) }
    }
  }

  companion object {
    /** Two cells of most phones: still the small size, with room for the mockup's face. */
    internal val ROOMY = 150.dp

    val SMALL = DpSize(110.dp, 110.dp)
    val SMALL_ROOMY = DpSize(ROOMY, ROOMY)
    val MEDIUM = DpSize(250.dp, 110.dp)
    val LARGE = DpSize(250.dp, 250.dp)

    /** A face's side, at most: the small size's, where there is room. */
    const val FACE_DP = 52


    private val FAMILIES = listOf(WidgetRefresher.SMALL, WidgetRefresher.MEDIUM, WidgetRefresher.LARGE)
  }
}

/** The faces of every size's rows by the person's identity, each decoded once; one that cannot be drawn is left out. */
internal suspend fun birthdayFaces(plans: Map<String, BirthdaysPlan>, face: suspend (BirthdayRow) -> Bitmap?): Map<String, Bitmap> =
  plans.values.flatMap { it.rows }.distinctBy { it.identity }.mapNotNull { row -> face(row)?.let { row.identity to it } }.toMap()

/** A Birthdays widget as drawn at the size it is drawn at. [link]: a tap that opens a link of the plan's, null for the app. */
@Composable
internal fun BirthdaysContent(plan: BirthdaysPlan, strings: Strings, colors: ColorProviders, now: Long, faces: Map<String, Bitmap>, link: (String?) -> Action) {
  GlanceTheme(colors) {
    WidgetFrame(link(plan.link)) {
      when {
        plan.message != null -> StatusMessageView(strings, plan.message, R.drawable.widget_gift)
        drawnFamily() == WidgetRefresher.SMALL -> Small(plan, strings, now, faces, link)
        else -> Rows(plan, strings, now, faces, link, large = drawnFamily() == WidgetRefresher.LARGE)
      }
    }
  }
}

/** Today's or tomorrow's first: their face and how old they turn, and who else; on a quiet day, who is next. */
@Composable
private fun Small(plan: BirthdaysPlan, strings: Strings, now: Long, faces: Map<String, Bitmap>, link: (String?) -> Action) {
  val row = plan.rows.firstOrNull()
  // Two narrow cells have room for a small face, or with the largest type for none; two of most phones' for the mockup's.
  val roomy = LocalSize.current.width >= BirthdaysWidget.ROOMY
  val largeType = LocalContext.current.resources.configuration.fontScale > 1.3f
  Column(GlanceModifier.fillMaxSize().padding(if (roomy) 14.dp else 10.dp)) {
    Header(plan.header, strings, now, muted = row == null)
    Spacer(GlanceModifier.defaultWeight())
    if (row != null) {
      Column(GlanceModifier.fillMaxWidth().clickable(link(row.link)).semantics { testTag = "row" }) {
        if (roomy || !largeType) {
          Face(row, faces[row.identity], if (roomy) 52.dp else 30.dp)
          Spacer(GlanceModifier.height(if (roomy) 8.dp else 4.dp))
        }
        Text(row.title.text(strings, now), GlanceModifier.semantics { testTag = "title" }, TextStyle(GlanceTheme.colors.onSurface, type(14), FontWeight.Bold), maxLines = 1)
      }
    } else {
      plan.title?.let { Text(it.text(strings, now), GlanceModifier.semantics { testTag = "title" }, TextStyle(GlanceTheme.colors.onSurface, type(14), FontWeight.Bold), maxLines = 2) }
    }
    plan.detail?.let {
      Spacer(GlanceModifier.height(if (row == null) 4.dp else 0.dp))
      // Who is next has a second line, unless the type is at its largest.
      val lines = if (row == null && (roomy || !largeType)) 2 else 1
      Text(it.text(strings, now), GlanceModifier.semantics { testTag = "detail" }, TextStyle(GlanceTheme.colors.onSurfaceVariant, type(12)), maxLines = lines)
    }
  }
}

/**
 * Medium: the header with today's date, today's and tomorrow's as rows and how many more, or on a quiet day the words and the next two.
 * Large: the header with "Next 30 days", and up to six rows, each with its day where it is not today or tomorrow.
 */
@Composable
private fun Rows(plan: BirthdaysPlan, strings: Strings, now: Long, faces: Map<String, Bitmap>, link: (String?) -> Action, large: Boolean) {
  val locale = strings.locale.locale
  Column(GlanceModifier.fillMaxSize().padding(horizontal = 14.dp, vertical = if (large) 12.dp else 8.dp)) {
    Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      Box(GlanceModifier.defaultWeight()) { Header(plan.header, strings, now, muted = false, icon = !large) }
      val aside = plan.today?.let { dayText(it, locale, "EEEdMMM") } ?: plan.subtitle?.text(strings, now)
      aside?.let { Text(it, GlanceModifier.semantics { testTag = "aside" }, TextStyle(GlanceTheme.colors.onSurfaceVariant, type(12), textAlign = TextAlign.End), maxLines = 1) }
    }
    Spacer(GlanceModifier.height(if (large) 10.dp else 4.dp))
    plan.title?.let {
      Text(it.text(strings, now), GlanceModifier.semantics { testTag = "title" }, TextStyle(GlanceTheme.colors.onSurface, type(14), FontWeight.Bold), maxLines = 1)
      Spacer(GlanceModifier.height(4.dp))
    }
    // One column of rows, each with its own space around it: a column of Glance draws ten children at most.
    Column(GlanceModifier.fillMaxWidth()) {
      for (row in plan.rows.take(rowsThatFit(large, plan.title != null))) {
        BirthdayLine(row, strings, now, faces[row.identity], link, dated = plan.quiet == true || large && row.whenText == null, GlanceModifier.padding(vertical = if (large) 4.dp else 1.dp), if (large) 34.dp else 32.dp)
      }
    }
    plan.more?.let {
      Spacer(GlanceModifier.height(2.dp))
      Text(it.text(strings, now), GlanceModifier.semantics { testTag = "more" }, TextStyle(GlanceTheme.colors.onSurfaceVariant, type(12)), maxLines = 1)
    }
  }
}

/**
 * How many rows the size drawn has room for, with the type as large as it is drawn: all six of the large size's at most, fewer where the
 * type is large or the widget low. Those that do not fit are left out rather than cut.
 */
@Composable
private fun rowsThatFit(large: Boolean, titled: Boolean): Int {
  val scale = LocalContext.current.resources.configuration.fontScale.coerceIn(1f, 1.3f)
  val row = maxOf(if (large) 34f else 32f, 32f * scale) + if (large) 8f else 2f
  val header = (if (large) 22f else 18f) * scale + (if (large) 10f else 4f) + if (titled) 22f * scale else 0f
  val room = LocalSize.current.height.value - (if (large) 24f else 16f) - header
  return maxOf(1, (room / row).toInt())
}

/** The gift and the header, in the accent colour; muted on a quiet day. */
@Composable
private fun Header(header: WidgetText?, strings: Strings, now: Long, muted: Boolean, icon: Boolean = true) {
  header ?: return
  val color = if (muted) GlanceTheme.colors.onSurfaceVariant else GlanceTheme.colors.primary
  Row(verticalAlignment = Alignment.CenterVertically) {
    if (icon) {
      Image(ImageProvider(R.drawable.widget_gift), null, GlanceModifier.size(16.dp), colorFilter = ColorFilter.tint(color))
      Spacer(GlanceModifier.width(6.dp))
    }
    Text(
      header.text(strings, now), GlanceModifier.semantics { testTag = "header" },
      TextStyle(if (icon) color else GlanceTheme.colors.onSurface, type(if (icon) 13 else 16), if (icon) FontWeight.Medium else FontWeight.Bold), maxLines = 1,
    )
  }
}

/** A row: the face, "Mia turns 4", the Space or the day, and a Today or Tomorrow badge; a tap opens the person. */
@Composable
private fun BirthdayLine(row: BirthdayRow, strings: Strings, now: Long, face: Bitmap?, link: (String?) -> Action, dated: Boolean, modifier: GlanceModifier, side: Dp) {
  val locale = strings.locale.locale
  val below = listOfNotNull(if (dated) dayText(row.day, locale, "EEEdMMM") else null, row.spaceName).joinToString(" · ").ifEmpty { null }
  Row(modifier.fillMaxWidth().clickable(link(row.link)).semantics { testTag = "row" }, verticalAlignment = Alignment.CenterVertically) {
    Face(row, face, side)
    Spacer(GlanceModifier.width(10.dp))
    Column(GlanceModifier.defaultWeight()) {
      Text(row.title.text(strings, now), style = TextStyle(GlanceTheme.colors.onSurface, type(13), FontWeight.Medium), maxLines = 1)
      below?.let { Text(it, style = TextStyle(GlanceTheme.colors.onSurfaceVariant, type(12)), maxLines = 1) }
    }
    row.whenText?.let { day ->
      val today = day == BirthdaysPlanner.TODAY
      Spacer(GlanceModifier.width(8.dp))
      Box(
        GlanceModifier.cornerRadius(999.dp).background(if (today) GlanceTheme.colors.primary else GlanceTheme.colors.secondaryContainer)
          .padding(horizontal = 8.dp, vertical = 2.dp).semantics { testTag = "badge" },
      ) {
        Text(
          strings.get(if (today) S.widget_birthdays_today else S.widget_birthdays_tomorrow),
          style = TextStyle(if (today) GlanceTheme.colors.onPrimary else GlanceTheme.colors.onSecondaryContainer, type(11), FontWeight.Bold), maxLines = 1,
        )
      }
    }
  }
}

/** Their face in a circle, or their initial where there is no picture of it. */
@Composable
private fun Face(row: BirthdayRow, face: Bitmap?, side: Dp) {
  val modifier = GlanceModifier.size(side).cornerRadius(side / 2).semantics {
    testTag = "face"
    contentDescription = row.name
  }
  if (face != null) {
    Image(ImageProvider(face), null, modifier, ContentScale.Crop)
  } else {
    Box(modifier.background(GlanceTheme.colors.secondaryContainer), Alignment.Center) {
      Text(row.name.trim().take(1).uppercase(), style = TextStyle(GlanceTheme.colors.onSecondaryContainer, type((side.value * .4f).roundToInt()), FontWeight.Bold), maxLines = 1)
    }
  }
}

/** [at], the start of a day where the phone is, as [skeleton] says it in the viewer's language ("Tue 15 Dec"). */
private fun dayText(at: Long, locale: Locale, skeleton: String): String =
  Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale))
