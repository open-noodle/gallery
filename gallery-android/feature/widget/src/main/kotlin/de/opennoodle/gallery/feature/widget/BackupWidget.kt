package de.opennoodle.gallery.feature.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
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
import androidx.glance.layout.fillMaxSize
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
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.ui.design.strings.Strings
import java.text.NumberFormat

/**
 * This phone's backup (`specs/2026-12-15-native-widgets-design.md`, "4. Backup"): a ring, what waits and when the server last took a
 * photo, red with the reason when backup stopped; from four cells by two "Back up now", or "Turn on" while it is off. From the shelf's
 * backup section, which the app writes as backup moves.
 */
class BackupWidget : GlanceAppWidget() {
  override val stateDefinition: GlanceStateDefinition<*>? = null

  override val sizeMode: SizeMode = SizeMode.Responsive(setOf(SMALL, MEDIUM))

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
      val now = remember(shown) { System.currentTimeMillis() }
      val family = drawnFamily()
      val plan = remember(shown, family) { BackupPlanner.plan(shown, family) }
      val colors = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) GlanceTheme.colors else remember(theme.preset) { widgetColors(theme.preset) }
      BackupContent(plan, widgets.strings(), colors, now) { link, backUp ->
        actionStartActivity(widgets.open(link?.let(::schemed)).apply { if (backUp) action = Widgets.BACK_UP_NOW })
      }
    }
  }

  companion object {
    val SMALL = DpSize(110.dp, 110.dp)
    val MEDIUM = DpSize(250.dp, 110.dp)
  }
}

/** The backup as drawn at the size it is drawn at. [link]: a tap that opens a link, the button's [backUp] starting a run as well. */
@Composable
internal fun BackupContent(plan: BackupPlan, strings: Strings, colors: ColorProviders, now: Long, link: (String?, backUp: Boolean) -> Action) {
  GlanceTheme(colors) {
    WidgetFrame(link(plan.link, false)) {
      when {
        plan.message != null -> StatusMessageView(strings, plan.message, R.drawable.widget_cloud)
        drawnFamily() == WidgetRefresher.SMALL -> Column(GlanceModifier.fillMaxSize().padding(12.dp)) {
          Ring(plan, strings, now, 44.dp)
          Spacer(GlanceModifier.defaultWeight())
          Words(plan, strings, now, wide = false)
        }
        else -> Row(GlanceModifier.fillMaxSize().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
          Ring(plan, strings, now, 76.dp)
          Spacer(GlanceModifier.width(14.dp))
          Column(GlanceModifier.defaultWeight()) {
            Words(plan, strings, now, wide = true)
            plan.action?.let { action ->
              Spacer(GlanceModifier.height(8.dp))
              ActionPill(action.text(strings, now), link(plan.link, !plan.isOff))
            }
          }
        }
      }
    }
  }
}

/** The title, and under it why it stopped, how many of how many with when, or when. */
@Composable
private fun Words(plan: BackupPlan, strings: Strings, now: Long, wide: Boolean) {
  val title = plan.title ?: return
  Text(title.text(strings, now), GlanceModifier.semantics { testTag = "title" }, TextStyle(GlanceTheme.colors.onSurface, type(if (wide) 15 else 14), FontWeight.Medium), maxLines = if (wide) 2 else 1)
  val time = plan.time?.takeIf { wide && plan.detail?.said == null }?.let { ago(it, now, strings.locale.locale) }
  val detail = listOfNotNull(plan.detail?.text(strings, now), time).joinToString(" · ").ifEmpty { null } ?: return
  Text(
    detail, GlanceModifier.semantics { testTag = "detail" },
    TextStyle(if (plan.alert) GlanceTheme.colors.error else GlanceTheme.colors.onSurfaceVariant, type(12)), maxLines = if (wide) 2 else 1,
  )
}

/** "Back up now" or "Turn on". */
@Composable
private fun ActionPill(label: String, action: Action) {
  Row(
    GlanceModifier.cornerRadius(999.dp).background(GlanceTheme.colors.primary).padding(horizontal = 12.dp, vertical = 6.dp).clickable(action)
      .semantics { testTag = "action" },
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Image(ImageProvider(R.drawable.widget_cloud), null, GlanceModifier.size(16.dp), colorFilter = ColorFilter.tint(GlanceTheme.colors.onPrimary))
    Spacer(GlanceModifier.width(6.dp))
    Text(label, style = TextStyle(GlanceTheme.colors.onPrimary, type(13), FontWeight.Medium), maxLines = 1)
  }
}

/** The share backed up as a ring, in red while backup stopped and grey while it is off, with the percentage inside. */
@Composable
private fun Ring(plan: BackupPlan, strings: Strings, now: Long, side: Dp) {
  val context = LocalContext.current
  val color = when {
    plan.alert -> GlanceTheme.colors.error
    plan.isOff -> GlanceTheme.colors.outline
    else -> GlanceTheme.colors.primary
  }.getColor(context).toArgb()
  val track = GlanceTheme.colors.surfaceVariant.getColor(context).toArgb()
  val pixels = (side.value * context.resources.displayMetrics.density).toInt()
  val ring = remember(plan.percent, color, track, pixels) { ring(plan.percent ?: 0, color, track, pixels) }
  Box(GlanceModifier.size(side).semantics { testTag = "ring"; plan.label?.let { contentDescription = it.text(strings, now) } }, Alignment.Center) {
    Image(ImageProvider(ring), null, GlanceModifier.size(side))
    plan.percent?.let { percent ->
      Text(
        NumberFormat.getPercentInstance(strings.locale.locale).format(percent / 100.0),
        style = TextStyle(GlanceTheme.colors.onSurface, type(if (side > 64.dp) 17 else 12), FontWeight.Bold), maxLines = 1,
      )
    }
  }
}

/** A ring [pixels] wide, [percent] of it in [color] from the top, clockwise, over [track]. */
internal fun ring(percent: Int, color: Int, track: Int, pixels: Int): Bitmap {
  val bitmap = createBitmap(pixels, pixels)
  val stroke = pixels * .11f
  val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = stroke
    strokeCap = Paint.Cap.ROUND
  }
  val box = RectF(stroke / 2, stroke / 2, pixels - stroke / 2, pixels - stroke / 2)
  Canvas(bitmap).apply {
    drawArc(box, 0f, 360f, false, paint.apply { this.color = track })
    if (percent > 0) drawArc(box, -90f, 360f * percent.coerceAtMost(100) / 100, false, paint.apply { this.color = color })
  }
  return bitmap
}
