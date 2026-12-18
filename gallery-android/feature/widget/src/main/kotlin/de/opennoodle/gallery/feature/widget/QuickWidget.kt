package de.opennoodle.gallery.feature.widget

import android.content.Context
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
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
import androidx.glance.text.TextStyle
import de.opennoodle.gallery.ui.design.strings.Strings

/**
 * Four doors of the app, one tap each (`specs/2026-12-15-native-widgets-design.md`, "8. Quick actions"): Search, Spaces, Back up and
 * Memories as tiles, two by two at the small size; at the medium size a search field above the four in a row. Nothing of the account is
 * shown, so it is the same signed in or not; a link that needs a session asks for one first, as every link does.
 */
class QuickWidget : GlanceAppWidget() {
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
      val theme by widgets.theme.collectAsState()
      val colors = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) GlanceTheme.colors else remember(theme.preset) { widgetColors(theme.preset) }
      val plan = QuickPlanner.plan(drawnFamily())
      QuickContent(plan, widgets.strings(), colors) { link -> actionStartActivity(widgets.open(schemed(link))) }
    }
  }

  companion object {
    /** Two cells of most phones: still the small size, with room for each tile's name under its icon. */
    internal val ROOMY = 150.dp

    val SMALL = DpSize(110.dp, 110.dp)
    val SMALL_ROOMY = DpSize(ROOMY, ROOMY)
    val MEDIUM = DpSize(250.dp, 110.dp)
  }
}

/** The Quick actions widget as drawn at the size it is drawn at, from its [plan]. [link]: a tap that opens a link, without its scheme. */
@Composable
internal fun QuickContent(plan: QuickPlan, strings: Strings, colors: ColorProviders, link: (String) -> Action) {
  GlanceTheme(colors) {
    WidgetFrame(null) {
      val field = plan.field
      if (field == null) {
        // Two narrow cells have room for the icons alone, their names said to TalkBack; most phones' two for the names too.
        val named = LocalSize.current.width >= QuickWidget.ROOMY
        val gap = if (named) 8.dp else 6.dp
        Column(GlanceModifier.fillMaxSize().padding(if (named) 10.dp else 8.dp)) {
          plan.tiles.chunked(2).forEachIndexed { index, row ->
            if (index > 0) Spacer(GlanceModifier.height(gap))
            Row(GlanceModifier.fillMaxWidth().defaultWeight()) {
              row.forEachIndexed { column, tile ->
                if (column > 0) Spacer(GlanceModifier.width(gap))
                Tile(tile, strings, link, GlanceModifier.defaultWeight(), named)
              }
            }
          }
        }
      } else {
        Column(GlanceModifier.fillMaxSize().padding(12.dp)) {
          SearchField(field, strings, link)
          Spacer(GlanceModifier.height(10.dp))
          Row(GlanceModifier.fillMaxWidth().defaultWeight()) {
            plan.tiles.forEachIndexed { index, tile ->
              if (index > 0) Spacer(GlanceModifier.width(6.dp))
              Tile(tile, strings, link, GlanceModifier.defaultWeight(), named = true)
            }
          }
        }
      }
    }
  }
}

/** "Search your photos", in a pill: opens search, its field ready for typing. */
@Composable
private fun SearchField(field: QuickItem, strings: Strings, link: (String) -> Action) {
  Row(
    GlanceModifier.fillMaxWidth().cornerRadius(999.dp).background(GlanceTheme.colors.secondaryContainer).padding(horizontal = 14.dp, vertical = 9.dp)
      .clickable(link(field.link)).semantics { testTag = "field" },
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Image(ImageProvider(R.drawable.widget_search), null, GlanceModifier.size(16.dp), colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurfaceVariant))
    Spacer(GlanceModifier.width(8.dp))
    Text(field.title.text(strings, 0), style = TextStyle(GlanceTheme.colors.onSurfaceVariant, type(13)), maxLines = 1)
  }
}

/** A tile: its icon at the top and its name at the bottom, or [named] false its icon alone in the middle; a tap opens its door. */
@Composable
private fun Tile(tile: QuickItem, strings: Strings, link: (String) -> Action, modifier: GlanceModifier, named: Boolean) {
  val label = tile.title.text(strings, 0)
  val box = modifier.fillMaxHeight().cornerRadius(14.dp).background(GlanceTheme.colors.secondaryContainer).clickable(link(tile.link))
    .semantics { testTag = "tile"; contentDescription = label }
  if (!named) {
    Box(box, Alignment.Center) { TileIcon(tile, 22) }
    return
  }
  Column(box.padding(horizontal = 8.dp, vertical = 9.dp)) {
    TileIcon(tile, 20)
    Spacer(GlanceModifier.defaultWeight())
    Text(label, style = TextStyle(GlanceTheme.colors.onSecondaryContainer, type(11), FontWeight.Medium), maxLines = 1)
  }
}

@Composable
private fun TileIcon(tile: QuickItem, side: Int) =
  Image(ImageProvider(iconOf(tile.id)), null, GlanceModifier.size(side.dp), colorFilter = ColorFilter.tint(GlanceTheme.colors.primary))

/** A tile's glyph, by its id. */
internal fun iconOf(id: String): Int = when (id) {
  QuickPlanner.SEARCH -> R.drawable.widget_search
  QuickPlanner.SPACES, QuickPlanner.SPACE -> R.drawable.widget_spaces
  QuickPlanner.BACKUP -> R.drawable.widget_cloud
  else -> R.drawable.widget_spark
}
