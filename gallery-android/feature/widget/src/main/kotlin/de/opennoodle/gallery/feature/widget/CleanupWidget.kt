package de.opennoodle.gallery.feature.widget

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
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
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings

/**
 * How much room could be freed, and where to start (`specs/2026-12-15-native-widgets-design.md`, "9. Cleanup"), from the Cleanup
 * overview's figures on the shelf: the size and Review at the small size, the size and the three largest queues, each with its first
 * photo, at the medium one. Nothing to choose. A tap opens Cleanup, a queue's on that queue; numbers older than a day say their age.
 */
class CleanupWidget : GlanceAppWidget() {
  override val stateDefinition: GlanceStateDefinition<*>? = null

  override val sizeMode: SizeMode = SizeMode.Responsive(setOf(SMALL, SMALL_ROOMY, MEDIUM))

  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val widgets = widgetsOf(context)
    provideContent {
      if (widgets == null) {
        val launch = remember { context.packageManager.getLaunchIntentForPackage(context.packageName) }
        GlanceTheme { WidgetFrame(launch?.let { actionStartActivity(it) }) { StatusMessageView(null, null) } }
        return@provideContent
      }
      val session by widgets.session.collectAsState()
      val contents by widgets.shelf.contents.collectAsState()
      val theme by widgets.theme.collectAsState()
      val account = (session as? SessionState.Active)?.session?.account
      val shown = if (account == null) ShelfContents.SignedOut else contents.of(account.local)
      val now = remember(shown) { widgets.now() }
      val plans = remember(shown, now) { FAMILIES.associateWith { CleanupPlanner.plan(shown, it, now) } }
      val pictures by produceState(emptyMap<String, Bitmap>(), plans) { value = cleanupPictures(plans) { ids, side -> widgets.cells(ids, side) } }
      val colors = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) GlanceTheme.colors else remember(theme.preset) { widgetColors(theme.preset) }
      CleanupContent(plans.getValue(drawnFamily()), widgets.strings(), colors, now, pictures) { link -> actionStartActivity(widgets.open(link?.let(::schemed))) }
    }
  }

  companion object {
    /** Two cells of most phones: still the small size, with room for the mockup's broom. */
    internal val ROOMY = 150.dp

    val SMALL = DpSize(110.dp, 110.dp)
    val SMALL_ROOMY = DpSize(ROOMY, ROOMY)
    val MEDIUM = DpSize(250.dp, 110.dp)

    /** A queue's picture's side, at most: a third of a wide medium widget. */
    const val CELL_DP = 110

    internal val FAMILIES = listOf(WidgetRefresher.SMALL, WidgetRefresher.MEDIUM)
  }
}

/** The pictures of every size's rows by their file, each photo decoded once, at a cell's size; one that cannot be drawn is left out. */
internal suspend fun cleanupPictures(plans: Map<String, CleanupPlan>, cells: suspend (Collection<RemoteId>, Int) -> Map<RemoteId, Bitmap>): Map<String, Bitmap> {
  val ids = plans.values.flatMap { it.rows }.mapNotNullTo(LinkedHashSet()) { row -> row.picture?.let(ShelfWriter::idOfFile) }
  return cells(ids, CleanupWidget.CELL_DP).mapKeys { (id, _) -> ShelfWriter.fileOf(id) }
}

/** A Cleanup widget as drawn at the size it is drawn at. [pictures] by file; [link]: a tap that opens a link of the plan's, null for the app. */
@Composable
internal fun CleanupContent(plan: CleanupPlan, strings: Strings, colors: ColorProviders, now: Long, pictures: Map<String, Bitmap>, link: (String?) -> Action) {
  GlanceTheme(colors) {
    WidgetFrame(link(plan.link)) {
      when {
        plan.message != null -> StatusMessageView(strings, plan.message, R.drawable.widget_clean)
        drawnFamily() == WidgetRefresher.SMALL -> Small(plan, strings, now, link)
        else -> Medium(plan, strings, now, pictures, link)
      }
    }
  }
}

/** The broom, the size in large type over "you could free", the age of old numbers, and Review. */
@Composable
private fun Small(plan: CleanupPlan, strings: Strings, now: Long, link: (String?) -> Action) {
  // Two narrow cells have room for the words and Review alone; most phones' two for the mockup's broom above them.
  val largeType = LocalContext.current.resources.configuration.fontScale > MOST_SCALE
  val roomy = LocalSize.current.height >= CleanupWidget.ROOMY && !largeType
  Column(GlanceModifier.fillMaxSize().padding(if (roomy) 14.dp else 10.dp)) {
    if (roomy || plan.empty && !largeType) Broom(32)
    Spacer(GlanceModifier.defaultWeight())
    if (plan.empty) {
      Title(plan, strings, now, maxLines = 2, size = 15, bold = true)
    } else {
      plan.bytes?.let {
        Text(size(it, strings.locale.locale), GlanceModifier.semantics { testTag = "bytes" }, TextStyle(GlanceTheme.colors.onSurface, type(if (roomy) 26 else 22), FontWeight.Bold), maxLines = 1)
      }
      // Large type keeps Review in the cells by cutting the words short.
      Title(plan, strings, now, maxLines = if (largeType) 1 else 2, size = 12, bold = false)
    }
    Stale(plan, strings, now)
    plan.action?.let { action ->
      Spacer(GlanceModifier.height(if (roomy) 8.dp else 4.dp))
      Box(
        GlanceModifier.cornerRadius(999.dp).background(GlanceTheme.colors.primary).padding(horizontal = 12.dp, vertical = 3.dp).clickable(link(plan.link))
          .semantics { testTag = "action" },
      ) {
        Text(action.text(strings, now), style = TextStyle(GlanceTheme.colors.onPrimary, type(12), FontWeight.Medium), maxLines = 1)
      }
    }
  }
}

/** "Cleanup" and the size to free over the three largest queues, side by side; or, with nothing in them, words that say so. */
@Composable
private fun Medium(plan: CleanupPlan, strings: Strings, now: Long, pictures: Map<String, Bitmap>, link: (String?) -> Action) {
  Column(GlanceModifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp)) {
    Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      Image(ImageProvider(R.drawable.widget_clean), null, GlanceModifier.size(16.dp), colorFilter = ColorFilter.tint(GlanceTheme.colors.primary))
      Spacer(GlanceModifier.width(6.dp))
      Text(strings.get(S.cleanup), GlanceModifier.defaultWeight(), TextStyle(GlanceTheme.colors.primary, type(13), FontWeight.Medium), maxLines = 1)
      if (!plan.empty) Title(plan, strings, now, maxLines = 1, size = 13, bold = true, end = true)
    }
    Stale(plan, strings, now, end = !plan.empty)
    Spacer(GlanceModifier.height(8.dp))
    if (plan.empty) {
      Box(GlanceModifier.fillMaxWidth().defaultWeight(), Alignment.Center) { Title(plan, strings, now, maxLines = 2, size = 15, bold = true) }
      return@Column
    }
    // A photo and an icon the same height, whatever the photo's shape: what the header, the age of old numbers and each queue's two
    // lines of words leave.
    val scale = LocalContext.current.resources.configuration.fontScale.coerceAtMost(MOST_SCALE)
    val side = (LocalSize.current.height - 28.dp - (if (plan.stale != null) 76.dp else 62.dp) * scale).coerceIn(16.dp, 96.dp)
    Row(GlanceModifier.fillMaxWidth().defaultWeight()) {
      plan.rows.forEachIndexed { index, row ->
        if (index > 0) Spacer(GlanceModifier.width(8.dp))
        Queue(row, strings, now, pictures[row.picture], side, link, GlanceModifier.defaultWeight())
      }
      // Fewer than three keep a third each.
      repeat(CleanupPlanner.ROWS - plan.rows.size) {
        Spacer(GlanceModifier.width(8.dp))
        Spacer(GlanceModifier.defaultWeight())
      }
    }
  }
}

/** A queue: its first photo or its icon, its name and its count; a tap opens Cleanup on it. */
@Composable
private fun Queue(row: CleanupRow, strings: Strings, now: Long, picture: Bitmap?, side: Dp, link: (String?) -> Action, modifier: GlanceModifier) {
  val name = row.name.text(strings, now)
  val count = row.countText?.text(strings, now) ?: "${row.count}"
  Column(modifier.clickable(link(row.link)).semantics { testTag = "row"; contentDescription = "$name, $count" }) {
    // The same height for a photo and an icon, whatever the photo's shape: what the header and the two lines of words leave.
    val box = GlanceModifier.fillMaxWidth().height(side).cornerRadius(10.dp)
    if (picture != null) {
      Box(box) { Image(ImageProvider(picture), null, GlanceModifier.fillMaxSize().semantics { testTag = "picture" }, ContentScale.Crop) }
    } else {
      Box(box.background(GlanceTheme.colors.secondaryContainer).semantics { testTag = "icon" }, Alignment.Center) {
        Image(ImageProvider(queueIcon(row.queue)), null, GlanceModifier.size(if (side < 40.dp) 16.dp else 22.dp), colorFilter = ColorFilter.tint(GlanceTheme.colors.onSecondaryContainer))
      }
    }
    Spacer(GlanceModifier.height(4.dp))
    Text(name, style = TextStyle(GlanceTheme.colors.onSurface, type(12), FontWeight.Medium), maxLines = 1)
    Text(count, style = TextStyle(GlanceTheme.colors.onSurfaceVariant, type(12)), maxLines = 1)
  }
}

@Composable
private fun Title(plan: CleanupPlan, strings: Strings, now: Long, maxLines: Int, size: Int, bold: Boolean, end: Boolean = false) {
  val title = plan.title ?: return
  Text(
    title.text(strings, now), GlanceModifier.semantics { testTag = "title" },
    TextStyle(
      if (bold) GlanceTheme.colors.onSurface else GlanceTheme.colors.onSurfaceVariant, type(size), if (bold) FontWeight.Bold else FontWeight.Normal,
      textAlign = if (end) TextAlign.End else TextAlign.Start,
    ),
    maxLines = maxLines,
  )
}

/** "as of Sunday", where the numbers are more than a day old. */
@Composable
private fun Stale(plan: CleanupPlan, strings: Strings, now: Long, end: Boolean = false) {
  val stale = plan.stale ?: return
  Text(
    stale.text(strings, now), GlanceModifier.fillMaxWidth().semantics { testTag = "stale" },
    TextStyle(GlanceTheme.colors.onSurfaceVariant, type(11), textAlign = if (end) TextAlign.End else TextAlign.Start), maxLines = 1,
  )
}

/** The broom in a tinted square, as the mockup's icon box. */
@Composable
private fun Broom(side: Int) {
  Box(GlanceModifier.size(side.dp).cornerRadius(8.dp).background(GlanceTheme.colors.secondaryContainer), Alignment.Center) {
    Image(ImageProvider(R.drawable.widget_clean), null, GlanceModifier.size((side * .6f).dp), colorFilter = ColorFilter.tint(GlanceTheme.colors.primary))
  }
}

/** A queue's glyph, as the Cleanup screen draws it. */
private fun queueIcon(queue: String): Int = when (queue) {
  "space_hogs" -> R.drawable.widget_cleanup_space_hogs
  "bursts" -> R.drawable.widget_cleanup_bursts
  "screenshots" -> R.drawable.widget_cleanup_screenshots
  "duplicates" -> R.drawable.widget_cleanup_duplicates
  else -> R.drawable.widget_cleanup_blurry
}
