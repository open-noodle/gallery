package de.opennoodle.gallery.feature.widget

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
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
import androidx.glance.text.TextStyle
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.ui.design.strings.Strings

/**
 * An album's or a Space's newest photos in a grid, with its name and count (`specs/2026-12-15-native-widgets-design.md`, "5. Album
 * or Space mosaic"), from the shelf alone. One layout per size, from one plan each; each photo is decoded once for all of them, at a
 * cell's size, the medium size's large one a little larger.
 */
class MosaicWidget : GlanceAppWidget() {
  override val stateDefinition: GlanceStateDefinition<*>? = null

  override val sizeMode: SizeMode = SizeMode.Responsive(setOf(SMALL, MEDIUM, LARGE))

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
      val source = account?.let { stored[widgetId]?.settings?.get(it.local)?.choice?.source }
      val shown = if (account == null) ShelfContents.SignedOut else contents.of(account.local)
      val now = remember(shown) { System.currentTimeMillis() }
      val plans = remember(source, shown, now) { FAMILIES.associateWith { MosaicPlanner.plan(source, shown, it, now) } }
      val pictures by produceState(emptyMap<RemoteId, Bitmap>(), plans) { value = mosaicPictures(plans) { ids, side -> widgets.cells(ids, side) } }
      val colors = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) GlanceTheme.colors else remember(theme.preset) { widgetColors(theme.preset) }
      MosaicContent(plans.getValue(drawnFamily()), widgets.strings(), colors, now, pictures) { link -> actionStartActivity(widgets.open(link?.let(::schemed))) }
    }
  }

  companion object {
    val SMALL = DpSize(110.dp, 110.dp)
    val MEDIUM = DpSize(250.dp, 110.dp)
    val LARGE = DpSize(250.dp, 250.dp)

    /** A cell's side, at most: a large widget's third. */
    const val CELL_DP = 120

    /** The medium size's large photo. */
    const val LEAD_DP = 180

    private val FAMILIES = listOf(WidgetRefresher.SMALL, WidgetRefresher.MEDIUM, WidgetRefresher.LARGE)
  }
}

/**
 * The pictures of every size's cells, each photo once: the medium size's first at [MosaicWidget.LEAD_DP], every other at
 * [MosaicWidget.CELL_DP]. [plans] by family; [cells] decodes some ids at a side in dp.
 */
internal suspend fun mosaicPictures(plans: Map<String, MosaicPlan>, cells: suspend (Collection<RemoteId>, Int) -> Map<RemoteId, Bitmap>): Map<RemoteId, Bitmap> {
  val lead = setOfNotNull(plans[WidgetRefresher.MEDIUM]?.cells?.firstOrNull()?.photo?.id)
  val rest = plans.values.flatMapTo(LinkedHashSet()) { it.photoIds() } - lead
  return cells(lead, MosaicWidget.LEAD_DP) + cells(rest, MosaicWidget.CELL_DP)
}

/** A mosaic as drawn at the size it is drawn at. [pictures]: the photos by id, those that are here; [link]: a tap that opens a link of the plan's, null for the app. */
@Composable
internal fun MosaicContent(plan: MosaicPlan, strings: Strings, colors: ColorProviders, now: Long, pictures: Map<RemoteId, Bitmap>, link: (String?) -> Action) {
  GlanceTheme(colors) {
    WidgetFrame(link(plan.link)) {
      when {
        plan.message != null -> StatusMessageView(strings, plan.message)
        else -> when (drawnFamily()) {
          WidgetRefresher.SMALL -> Small(plan, strings, now, pictures)
          WidgetRefresher.MEDIUM -> Medium(plan, strings, now, pictures, link)
          else -> Large(plan, strings, now, pictures, link)
        }
      }
    }
  }
}

/** Two by two, the name and count over them at the bottom. */
@Composable
private fun Small(plan: MosaicPlan, strings: Strings, now: Long, pictures: Map<RemoteId, Bitmap>) {
  Grid(plan.cells, 2, 2, pictures, link = null, gap = 2)
  Image(ImageProvider(R.drawable.widget_shade), null, GlanceModifier.fillMaxSize(), ContentScale.FillBounds)
  Column(GlanceModifier.fillMaxSize().padding(12.dp), verticalAlignment = Alignment.Bottom) {
    Text(plan.name.orEmpty(), GlanceModifier.semantics { testTag = "name" }, TextStyle(ON_PHOTO, type(14), FontWeight.Bold), maxLines = 2)
    plan.countText?.let { Text(it.text(strings, now), GlanceModifier.semantics { testTag = "count" }, TextStyle(ON_PHOTO_SOFT, type(12)), maxLines = 1) }
  }
}

/** One large photo at the start, two by two beside it, and a badge with the name and count. */
@Composable
private fun Medium(plan: MosaicPlan, strings: Strings, now: Long, pictures: Map<RemoteId, Bitmap>, link: (String?) -> Action) {
  Row(GlanceModifier.fillMaxSize()) {
    Box(GlanceModifier.defaultWeight().fillMaxHeight()) {
      plan.cells.firstOrNull()?.let { Cell(it, pictures, link, GlanceModifier.fillMaxSize(), rounded = false) }
    }
    Spacer(GlanceModifier.width(2.dp))
    Box(GlanceModifier.defaultWeight().fillMaxHeight()) { Grid(plan.cells.drop(1), 2, 2, pictures, link, gap = 2) }
  }
  Box(GlanceModifier.fillMaxSize().padding(10.dp), Alignment.TopStart) {
    Row(
      GlanceModifier.background(BADGE).cornerRadius(999.dp).padding(horizontal = 9.dp, vertical = 4.dp).semantics { testTag = "badge" },
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Mark(plan, onPhoto = true)
      Spacer(GlanceModifier.width(6.dp))
      val count = plan.count?.let { " · " + java.text.NumberFormat.getIntegerInstance(strings.locale.locale).format(it) }.orEmpty()
      Text(plan.name.orEmpty() + count, GlanceModifier.semantics { testTag = "name" }, TextStyle(ON_PHOTO, type(12), FontWeight.Medium), maxLines = 1)
    }
  }
}

/** A header (the Space's colour or an album's mark, the name, the count and who added last), then three by three. */
@Composable
private fun Large(plan: MosaicPlan, strings: Strings, now: Long, pictures: Map<RemoteId, Bitmap>, link: (String?) -> Action) {
  Column(GlanceModifier.fillMaxSize()) {
    Row(GlanceModifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
      Mark(plan, onPhoto = false)
      Spacer(GlanceModifier.width(10.dp))
      Column(GlanceModifier.defaultWeight()) {
        Text(plan.name.orEmpty(), GlanceModifier.semantics { testTag = "name" }, TextStyle(GlanceTheme.colors.onSurface, type(15), FontWeight.Bold), maxLines = 1)
        val line = listOfNotNull(plan.countText, plan.detail).joinToString(" · ") { it.text(strings, now) }
        if (line.isNotEmpty()) Text(line, GlanceModifier.semantics { testTag = "detail" }, TextStyle(GlanceTheme.colors.onSurfaceVariant, type(12)), maxLines = 1)
      }
    }
    Box(GlanceModifier.fillMaxWidth().defaultWeight().padding(start = 3.dp, end = 3.dp, bottom = 3.dp)) { Grid(plan.cells, 3, 3, pictures, link, gap = 3) }
  }
}

/** A Space's colour dot, or an album's mark. */
@Composable
private fun Mark(plan: MosaicPlan, onPhoto: Boolean) {
  if (plan.family == ShelfCollection.SPACE) {
    val side = if (onPhoto) 8.dp else 12.dp
    Box(GlanceModifier.size(side).cornerRadius(side / 2).background(spaceColor(plan.color)).semantics { testTag = "dot" }) {}
  } else {
    Image(
      ImageProvider(R.drawable.widget_album), null, GlanceModifier.size(if (onPhoto) 13.dp else 18.dp).semantics { testTag = "album" },
      colorFilter = ColorFilter.tint(if (onPhoto) ON_PHOTO else GlanceTheme.colors.primary),
    )
  }
}

/** [rows] by [columns] cells, filled in order; those without a photo are empty. */
@Composable
private fun Grid(cells: List<MosaicCell>, rows: Int, columns: Int, pictures: Map<RemoteId, Bitmap>, link: ((String?) -> Action)?, gap: Int) {
  Column(GlanceModifier.fillMaxSize()) {
    for (line in 0 until rows) {
      if (line > 0) Spacer(GlanceModifier.height(gap.dp))
      Row(GlanceModifier.fillMaxWidth().defaultWeight()) {
        for (at in 0 until columns) {
          if (at > 0) Spacer(GlanceModifier.width(gap.dp))
          val cell = cells.getOrNull(line * columns + at)
          val modifier = GlanceModifier.defaultWeight().fillMaxHeight()
          if (cell == null) Box(modifier.background(GlanceTheme.colors.surfaceVariant)) {} else Cell(cell, pictures, link, modifier, rounded = false)
        }
      }
    }
  }
}

@Composable
private fun Cell(cell: MosaicCell, pictures: Map<RemoteId, Bitmap>, link: ((String?) -> Action)?, modifier: GlanceModifier, rounded: Boolean) {
  val clicked = cell.link?.let { to -> link?.let { modifier.clickable(it(to)) } } ?: modifier
  Box((if (rounded) clicked.cornerRadius(6.dp) else clicked).background(GlanceTheme.colors.surfaceVariant).semantics { testTag = "cell" }) {
    pictures[cell.photo.id]?.let { Image(ImageProvider(it), null, GlanceModifier.fillMaxSize(), ContentScale.Crop) }
  }
}
