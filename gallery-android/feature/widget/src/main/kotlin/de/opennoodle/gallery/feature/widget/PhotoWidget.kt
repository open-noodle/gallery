package de.opennoodle.gallery.feature.widget

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.action.Action
import androidx.glance.action.clickable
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
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.semantics.semantics
import androidx.glance.semantics.testTag
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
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

/** One photo, filling the widget. What it shows is in the [WidgetStore]: nothing of it is kept by Glance. */
sealed class PhotoWidget(val kind: WidgetKind) : GlanceAppWidget() {
  override val stateDefinition: GlanceStateDefinition<*>? = null

  /** One layout for every size: it is a picture, and its bitmap is sent once. */
  override val sizeMode = SizeMode.Single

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
    val first = widgets?.let { it.view(widgetId).picture(it.store) }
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
      val bitmap by produceState(first, view) { value = view.picture(widgets.store) }
      val colors = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) GlanceTheme.colors else remember(theme.preset) { widgetColors(theme.preset) }
      WidgetContent(view, bitmap, widgets.strings(), colors, actionStartActivity(intent(widgets, view)))
    }
  }

  private fun intent(widgets: Widgets, view: WidgetView): Intent = widgets.open(view.route()?.let(::linkTo))

  private suspend fun WidgetView.picture(store: WidgetStore): Bitmap? = when (this) {
    is WidgetView.Photo -> withContext(Dispatchers.IO) { read(store.picture(photo)) }
    is WidgetView.Without, WidgetView.SignIn -> null
  }

  private fun read(file: File): Bitmap? = BitmapFactory.decodeFile(file.path)
}

class RandomWidget : PhotoWidget(WidgetKind.Random)

class MemoriesWidget : PhotoWidget(WidgetKind.Memories)

internal fun widgetOf(kind: WidgetKind): PhotoWidget = when (kind) {
  WidgetKind.Random -> RandomWidget()
  WidgetKind.Memories -> MemoriesWidget()
}

@Composable
internal fun WidgetContent(view: WidgetView, bitmap: Bitmap?, strings: Strings, colors: ColorProviders, open: Action) {
  GlanceTheme(colors) {
    WidgetFrame(open) {
      when (view) {
        is WidgetView.Photo -> if (bitmap == null) Message(strings, NoPhoto.Loading) else Photo(view.photo, bitmap, strings)
        is WidgetView.Without -> Message(strings, view.reason)
        WidgetView.SignIn -> Message(strings, null)
      }
    }
  }
}

@Composable
private fun WidgetFrame(open: Action?, content: @Composable () -> Unit) {
  Box(
    GlanceModifier.fillMaxSize().appWidgetBackground().background(GlanceTheme.colors.widgetBackground).systemCorners()
      .semantics { testTag = "widget" }.run { if (open == null) this else clickable(open) },
    Alignment.Center,
  ) { content() }
}

@Composable
private fun Photo(photo: ShownPhoto, bitmap: Bitmap, strings: Strings) {
  Image(ImageProvider(bitmap), photo.description(strings), GlanceModifier.fillMaxSize().systemCorners().semantics { testTag = "photo" }, ContentScale.Crop)
  val title = photo.title?.text(strings) ?: return
  Box(GlanceModifier.fillMaxSize().padding(8.dp), Alignment.BottomStart) {
    Text(
      title, GlanceModifier.background(SCRIM).cornerRadius(12.dp).padding(horizontal = 10.dp, vertical = 5.dp).semantics { testTag = "title" },
      TextStyle(ColorProvider(OnPhoto.content), 14.sp, FontWeight.Medium), maxLines = 2,
    )
  }
}

/** [reason] null: sign in. Without [strings] the app did not start. */
@Composable
private fun Message(strings: Strings?, reason: NoPhoto?) {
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
          NoPhoto.AlbumEmpty -> S.widget_album_empty
          NoPhoto.Missing -> S.widget_album_missing
          NoPhoto.Waiting -> S.widget_album_waiting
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
private fun GlanceModifier.systemCorners() =
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) cornerRadius(android.R.dimen.system_app_widget_background_radius) else this

internal fun PhotoTitle.text(strings: Strings): String = when (this) {
  PhotoTitle.Favorites -> strings.get(S.favorites)
  is PhotoTitle.Album -> name
  is PhotoTitle.YearsAgo -> strings.get(S.years_ago, "years" to years)
}

internal fun ShownPhoto.description(strings: Strings): String = when (val day = takenOn) {
  null -> strings.get(S.image)
  else -> strings.get(
    S.image_alt_text_date, "isVideo" to "false",
    "date" to LocalDate.ofEpochDay(day).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(strings.locale.locale)),
  )
}

/** Legible over any photo. */
private val SCRIM = ColorProvider(OnPhoto.scrim)
