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
import de.opennoodle.gallery.ui.design.strings.Strings
import java.text.NumberFormat

/**
 * What is new in a Space, or in all of them (`specs/2026-12-15-native-widgets-design.md`, "3. Space pulse"), from the shelf alone: the
 * writer puts the Spaces' facts there. One layout per size, from one plan each; the photos of all of them are decoded once, at a
 * cell's size.
 */
class PulseWidget : GlanceAppWidget() {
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
      val source = account?.let { stored[widgetId]?.settings?.get(it.local)?.choice?.source } ?: WidgetSource.Spaces
      val shown = if (account == null) ShelfContents.SignedOut else contents.of(account.local)
      val now = remember(shown) { System.currentTimeMillis() }
      val plans = remember(source, shown, now) { FAMILIES.associateWith { PulsePlanner.plan(source, shown, it, now) } }
      val ids = remember(plans) { plans.values.flatMapTo(LinkedHashSet()) { it.photoIds() } }
      val pictures by produceState(emptyMap<RemoteId, Bitmap>(), ids) { value = widgets.cells(ids, CELL_DP) }
      val colors = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) GlanceTheme.colors else remember(theme.preset) { widgetColors(theme.preset) }
      PulseContent(plans.getValue(drawnFamily()), widgets.strings(), colors, now, pictures) { link -> actionStartActivity(widgets.open(link?.let(::schemed))) }
    }
  }

  companion object {
    val SMALL = DpSize(110.dp, 110.dp)
    val MEDIUM = DpSize(250.dp, 110.dp)
    val LARGE = DpSize(250.dp, 250.dp)

    /** A cell's side, at most: a medium widget's half is two of them. */
    const val CELL_DP = 96

    private val FAMILIES = listOf(WidgetRefresher.SMALL, WidgetRefresher.MEDIUM, WidgetRefresher.LARGE)
  }
}

/** The photos a plan draws. */
internal fun PulsePlan.photoIds(): List<RemoteId> =
  listOfNotNull(space?.cover?.id) + space?.photos.orEmpty().map { it.id } + rows.mapNotNull { it.cover?.id }

/** A link of the shelf's, as the app opens it. */
internal fun schemed(link: String) = "noodle-gallery://$link"

/**
 * A pulse as drawn at the size it is drawn at. [pictures]: the photos by id, those that are here; [link]: a tap that opens a link of
 * the plan's, null for the app.
 */
@Composable
internal fun PulseContent(plan: PulsePlan, strings: Strings, colors: ColorProviders, now: Long, pictures: Map<RemoteId, Bitmap>, link: (String?) -> Action) {
  GlanceTheme(colors) {
    WidgetFrame(link(plan.link)) {
      val space = plan.space
      when {
        plan.message != null -> StatusMessageView(strings, plan.message)
        plan.title != null -> SpaceList(plan, strings, now, pictures, link)
        space != null -> when (drawnFamily()) {
          WidgetRefresher.SMALL -> SmallSpace(space, strings, now, pictures)
          WidgetRefresher.MEDIUM -> Row(GlanceModifier.fillMaxSize()) {
            Box(GlanceModifier.defaultWeight().fillMaxHeight().padding(14.dp)) { Counts(space, strings, now, large = false) }
            Box(GlanceModifier.defaultWeight().fillMaxHeight().padding(top = 8.dp, bottom = 8.dp, end = 8.dp)) { Photos(space, strings, pictures, link) }
          }
          else -> Column(GlanceModifier.fillMaxSize()) {
            Box(GlanceModifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 10.dp)) { Counts(space, strings, now, large = true) }
            Box(GlanceModifier.fillMaxWidth().defaultWeight().padding(start = 8.dp, end = 8.dp, bottom = 8.dp)) { Photos(space, strings, pictures, link) }
          }
        }
      }
    }
  }
}

/** Its name with the Space's colour. */
@Composable
private fun SpaceName(space: PulseCard) {
  Row(verticalAlignment = Alignment.CenterVertically) {
    Box(GlanceModifier.size(8.dp).cornerRadius(4.dp).background(spaceColor(space.color))) {}
    Spacer(GlanceModifier.width(6.dp))
    Text(space.name, GlanceModifier.semantics { testTag = "name" }, TextStyle(GlanceTheme.colors.onSurface, type(13), FontWeight.Medium), maxLines = 1)
  }
}

/** The new count large, or what stands for it. */
@Composable
private fun Count(count: Int, strings: Strings, size: Int) {
  Text(
    NumberFormat.getIntegerInstance(strings.locale.locale).format(count), GlanceModifier.semantics { testTag = "count" },
    TextStyle(GlanceTheme.colors.primary, type(size), FontWeight.Bold), maxLines = 1,
  )
}

@Composable
private fun Caption(text: WidgetText?, strings: Strings, now: Long, tag: String = "caption", soft: Boolean = false, lines: Int = 2) {
  text ?: return
  Text(
    text.text(strings, now), GlanceModifier.semantics { testTag = tag },
    TextStyle(if (soft) GlanceTheme.colors.onSurfaceVariant else GlanceTheme.colors.onSurface, type(if (soft) 12 else 13)), maxLines = lines,
  )
}

/** Two cells by two: name, count, "new photos" and who added the last; with nothing to count, the cover under the name. */
@Composable
private fun SmallSpace(space: PulseCard, strings: Strings, now: Long, pictures: Map<RemoteId, Bitmap>) {
  val cover = space.cover?.id?.let(pictures::get)
  if (space.count == null && cover != null) {
    Image(ImageProvider(cover), null, GlanceModifier.fillMaxSize().semantics { testTag = "cover" }, ContentScale.Crop)
    Image(ImageProvider(R.drawable.widget_shade), null, GlanceModifier.fillMaxSize(), ContentScale.FillBounds)
    Column(GlanceModifier.fillMaxSize().padding(12.dp), verticalAlignment = Alignment.Bottom) {
      Text(space.name, GlanceModifier.semantics { testTag = "name" }, TextStyle(ON_PHOTO, type(13), FontWeight.Medium), maxLines = 2)
      space.caption?.let { Text(it.text(strings, now), GlanceModifier.semantics { testTag = "caption" }, TextStyle(ON_PHOTO_SOFT, type(12)), maxLines = 2) }
    }
    return
  }
  Column(GlanceModifier.fillMaxSize().padding(12.dp)) {
    SpaceName(space)
    Spacer(GlanceModifier.defaultWeight())
    Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      Box(GlanceModifier.defaultWeight()) { space.count?.let { Count(it, strings, 30) } }
      space.contributor?.let { Avatar(it) }
    }
    Caption(space.caption, strings, now, lines = 1)
  }
}

/** Who added the last, as the app draws someone without a picture: their initial on their colour. */
@Composable
private fun Avatar(who: ShelfContributor) {
  Box(
    GlanceModifier.size(22.dp).cornerRadius(11.dp).background(spaceColor(who.color)).semantics { testTag = "avatar"; contentDescription = who.name },
    Alignment.Center,
  ) {
    Text(who.name.take(1).uppercase(), style = TextStyle(ON_PHOTO, type(11), FontWeight.Bold), maxLines = 1)
  }
}

/** Name, count, who and when, from the top. */
@Composable
private fun Counts(space: PulseCard, strings: Strings, now: Long, large: Boolean) {
  Column(GlanceModifier.fillMaxWidth()) {
    SpaceName(space)
    Spacer(GlanceModifier.height(if (large) 6.dp else 4.dp))
    space.count?.let { Count(it, strings, if (large) 36 else 30) }
    Caption(space.caption, strings, now)
    Caption(space.detail, strings, now, tag = "detail", soft = true)
  }
}

/** The newest photos, two by two, the rest counted on the last; the cover where nothing is new. Each opens its photo. */
@Composable
private fun Photos(space: PulseCard, strings: Strings, pictures: Map<RemoteId, Bitmap>, link: (String?) -> Action) {
  val cells = space.photos.ifEmpty { listOfNotNull(space.cover) }
  if (cells.isEmpty()) return
  if (cells.size == 1) {
    Cell(cells[0], pictures, link, GlanceModifier.fillMaxSize(), space.more, strings)
    return
  }
  Column(GlanceModifier.fillMaxSize()) {
    val rows = cells.chunked(2)
    rows.forEachIndexed { line, row ->
      Row(GlanceModifier.fillMaxWidth().defaultWeight()) {
        row.forEachIndexed { at, photo ->
          if (at > 0) Spacer(GlanceModifier.width(4.dp))
          Cell(photo, pictures, link, GlanceModifier.defaultWeight().fillMaxHeight(), space.more.takeIf { photo == cells.last() }, strings)
        }
        if (row.size == 1) Spacer(GlanceModifier.defaultWeight())
      }
      if (line < rows.lastIndex) Spacer(GlanceModifier.height(4.dp))
    }
  }
}

@Composable
private fun Cell(photo: ShelfPhoto, pictures: Map<RemoteId, Bitmap>, link: (String?) -> Action, modifier: GlanceModifier, more: Int?, strings: Strings) {
  Box(modifier.cornerRadius(10.dp).background(GlanceTheme.colors.surfaceVariant).clickable(link(photo.link)).semantics { testTag = "cell" }, Alignment.Center) {
    pictures[photo.id]?.let { Image(ImageProvider(it), null, GlanceModifier.fillMaxSize(), ContentScale.Crop) }
    if (more != null && more > 0) {
      Box(GlanceModifier.fillMaxSize().background(BADGE), Alignment.Center) {
        Text("+" + NumberFormat.getIntegerInstance(strings.locale.locale).format(more), GlanceModifier.semantics { testTag = "more" }, TextStyle(ON_PHOTO, type(15), FontWeight.Bold))
      }
    }
  }
}

/** Four by four, All Spaces: how many have new photos, then a row each, new first. */
@Composable
private fun SpaceList(plan: PulsePlan, strings: Strings, now: Long, pictures: Map<RemoteId, Bitmap>, link: (String?) -> Action) {
  Column(GlanceModifier.fillMaxSize().padding(14.dp)) {
    Text(plan.title!!.text(strings, now), GlanceModifier.semantics { testTag = "title" }, TextStyle(GlanceTheme.colors.onSurface, type(16), FontWeight.Bold), maxLines = 1)
    plan.subtitle?.let { Text(it.text(strings, now), GlanceModifier.semantics { testTag = "subtitle" }, TextStyle(GlanceTheme.colors.onSurfaceVariant, type(12)), maxLines = 1) }
    Spacer(GlanceModifier.height(8.dp))
    for (row in plan.rows) {
      Row(GlanceModifier.fillMaxWidth().padding(vertical = 4.dp).clickable(link(row.link)).semantics { testTag = "row" }, verticalAlignment = Alignment.CenterVertically) {
        Thumb(row.cover?.id?.let(pictures::get), 40.dp)
        Spacer(GlanceModifier.width(10.dp))
        Column(GlanceModifier.defaultWeight()) {
          Text(row.name, style = TextStyle(GlanceTheme.colors.onSurface, type(13), FontWeight.Medium), maxLines = 1)
          row.text?.let { Text(it.text(strings, now), style = TextStyle(GlanceTheme.colors.onSurfaceVariant, type(12)), maxLines = 1) }
        }
        row.count?.let { count ->
          Spacer(GlanceModifier.width(8.dp))
          Box(GlanceModifier.cornerRadius(999.dp).background(spaceColor(row.color)).padding(horizontal = 8.dp, vertical = 2.dp).semantics { testTag = "badge" }) {
            Text(NumberFormat.getIntegerInstance(strings.locale.locale).format(count), style = TextStyle(ON_PHOTO, type(12), FontWeight.Bold, textAlign = TextAlign.Center), maxLines = 1)
          }
        }
      }
    }
  }
}

@Composable
private fun Thumb(bitmap: Bitmap?, side: Dp) {
  val modifier = GlanceModifier.size(side).cornerRadius(8.dp)
  if (bitmap == null) Box(modifier.background(GlanceTheme.colors.surfaceVariant)) {}
  else Image(ImageProvider(bitmap), null, modifier, ContentScale.Crop)
}
