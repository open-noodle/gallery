package de.opennoodle.gallery.feature.widget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.GlanceRemoteViews
import androidx.glance.appwidget.action.actionStartActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.ui.design.strings.AppLocale
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import de.opennoodle.gallery.ui.design.theme.ColorPreset
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/** What a launcher draws: the widget's own RemoteViews, applied. From two cells by two to four by four. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w800dp-h800dp-xhdpi")
class WidgetPicturesTest {
  private val photo = ShownPhoto(anna.local, id(7), 1, takenOn = 18_263)

  private fun tint(colors: IntArray): Bitmap = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888).also { out ->
    Canvas(out).drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 160f, 160f, colors, null, Shader.TileMode.CLAMP) })
  }

  private fun landscape(): Bitmap = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888).also { out ->
    val paint = Paint().apply { shader = LinearGradient(0f, 0f, 640f, 480f, intArrayOf(Color.rgb(250, 240, 200), Color.rgb(90, 160, 210), Color.rgb(20, 60, 50)), null, Shader.TileMode.CLAMP) }
    Canvas(out).drawPaint(paint)
  }

  @OptIn(ExperimentalGlanceRemoteViewsApi::class)
  private fun picture(
    name: String, view: WidgetView, size: DpSize = DpSize(110.dp, 110.dp), dark: Boolean = false, language: String = "en", fontScale: Float = 1f,
    frame: Boolean = false,
  ) {
    RuntimeEnvironment.setQualifiers("+$language-${if (language == "ar") "ldrtl" else "ldltr"}-${if (dark) "night" else "notnight"}")
    RuntimeEnvironment.setFontScale(fontScale)
    val activity = Robolectric.buildActivity(Activity::class.java).apply { get().setTheme(android.R.style.Theme_Material_Light_NoActionBar) }.setup().get()
    val context: Context = activity
    // As in the app's manifest.
    activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
    val strings = StringsLoader(context).load(AppLocale(language))
    val bitmap = (view as? WidgetView.Photo)?.let { landscape() }
    val views = runBlocking {
      GlanceRemoteViews().compose(context, size) {
        WidgetContent(
          view, bitmap, strings, widgetColors(ColorPreset.Indigo), actionStartActivity(Intent("open").setClassName("app", "Main")),
          (view as? WidgetView.Photo)?.photo?.memories.orEmpty().mapIndexed { at, _ -> tint(THUMBS[at % THUMBS.size]) },
          controls = if (frame) ::frameControl else null,
        )
      }.remoteViews
    }
    draw(name, activity, size, language == "ar") { views.apply(context, it) }
  }

  @OptIn(ExperimentalRoborazziApi::class)
  private fun draw(name: String, activity: Activity, size: DpSize, isRightToLeft: Boolean, inflate: (FrameLayout) -> View) {
    val density = activity.resources.displayMetrics.density
    val frame = FrameLayout(activity)
    frame.layoutDirection = if (isRightToLeft) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
    val drawn = inflate(frame)
    frame.addView(drawn, FrameLayout.LayoutParams((size.width.value * density).toInt(), (size.height.value * density).toInt()))
    activity.setContentView(frame, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
    Shadows.shadowOf(Looper.getMainLooper()).idle()
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    drawn.captureRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
  }

  /** What the launcher's list of widgets shows, before there is one. */
  private fun fixed(name: String, layout: Int, size: DpSize = DpSize(110.dp, 110.dp)) {
    val activity = Robolectric.buildActivity(Activity::class.java).apply { get().setTheme(android.R.style.Theme_Material_Light_NoActionBar) }.setup().get()
    draw(name, activity, size, false) { LayoutInflater.from(activity).inflate(layout, it, false) }
  }

  @Test fun previewOfRandom() = fixed("preview-random", R.layout.widget_preview_random)
  @Test fun previewOfMemories() = fixed("preview-memories", R.layout.widget_preview_memories)
  @Test fun beforeTheFirstTime() = fixed("widget-loading", R.layout.widget_loading)

  private val years = WidgetView.Photo(photo.copy(title = PhotoTitle.YearsAgo(5), memory = id(9)))
  private val album = WidgetView.Photo(photo.copy(title = PhotoTitle.Album("Winter in the mountains, with everybody who came along")))

  @Test fun photo() = picture("widget-2x2", WidgetView.Photo(photo))
  @Test fun memory() = picture("widget-memory-2x2", years)
  @Test fun longName() = picture("widget-name-2x2", album)
  @Test fun wide() = picture("widget-name-4x2", album, DpSize(330.dp, 150.dp))
  @Test fun tall() = picture("widget-memory-2x4", years, DpSize(150.dp, 330.dp))
  @Test fun large() = picture("widget-memory-4x4", years, DpSize(330.dp, 330.dp))
  @Test fun rightToLeft() = picture("widget-memory-rtl", years, DpSize(250.dp, 150.dp), language = "ar")
  @Test fun largestFont() = picture("widget-name-font-200", album, fontScale = 2f)
  @Test fun signIn() = picture("widget-sign-in", WidgetView.SignIn)
  @Test fun signInDark() = picture("widget-sign-in-dark", WidgetView.SignIn, dark = true)
  @Test fun signInRightToLeft() = picture("widget-sign-in-rtl", WidgetView.SignIn, language = "ar")
  @Test fun signInLargestFont() = picture("widget-sign-in-font-200", WidgetView.SignIn, language = "de", fontScale = 2f)
  @Test fun unreachable() = picture("widget-unreachable", WidgetView.Without(NoPhoto.Unreachable), DpSize(250.dp, 110.dp))
  @Test fun empty() = picture("widget-empty-dark", WidgetView.Without(NoPhoto.Empty), dark = true)

  // Batch 1: the photo frame and on this day, each size

  private val small = DpSize(110.dp, 110.dp)
  private val medium = DpSize(330.dp, 150.dp)
  private val large = DpSize(330.dp, 330.dp)

  private val dolomites = WidgetView.Photo(
    photo.copy(title = PhotoTitle.Place("Dolomites", 20_334), ownerName = "Tom", source = ShownSource("space", "Climbing crew", "green"), space = id(60)),
  )
  private val lisbon = WidgetView.Photo(photo.copy(title = PhotoTitle.Place("Lisbon", 19_845), source = ShownSource("favorites")))

  @Test fun frameSmall() = picture("frame-small", dolomites, small, frame = true)
  @Test fun frameMedium() = picture("frame-medium", dolomites, medium, frame = true)
  @Test fun frameLarge() = picture("frame-large", lisbon, large, frame = true)
  @Test fun frameLargeDark() = picture("frame-large-dark", dolomites, large, dark = true, frame = true)
  @Test fun frameMediumRightToLeft() = picture("frame-medium-rtl", dolomites, medium, language = "ar", frame = true)
  @Test fun frameLargeLargestFont() = picture("frame-large-font-200", dolomites, large, language = "de", fontScale = 2f, frame = true)
  @Test fun frameName() = picture("frame-name-medium", WidgetView.Photo(photo.copy(title = PhotoTitle.Album("Climbing crew"), ownerName = "Tom")), medium, frame = true)
  @Test fun frameSpaceMissing() = picture("frame-space-missing", WidgetView.Without(NoPhoto.Missing, "space"), medium, dark = true, frame = true)

  private val snow = WidgetView.Photo(
    photo.copy(
      title = PhotoTitle.YearsAgo(3), memory = id(90), count = 24, takenOn = 19_706,
      memories = listOf(
        ShownMemory(id(90), id(7), 3, 24, 19_706), ShownMemory(id(91), id(8), 5, 61, 18_976), ShownMemory(id(92), id(9), 7, 12, 18_245),
        ShownMemory(id(93), id(10), 10, 3, 17_150),
      ),
    ),
  )

  @Test fun memoriesSmall() = picture("memories-small", snow, small)
  @Test fun memoriesMedium() = picture("memories-medium", snow, medium)
  @Test fun memoriesLarge() = picture("memories-large", snow, large)
  @Test fun memoriesLargeDark() = picture("memories-large-dark", snow, large, dark = true)
  @Test fun memoriesMediumRightToLeft() = picture("memories-medium-rtl", snow, medium, language = "ar")
  @Test fun memoriesMediumLargestFont() = picture("memories-medium-font-200", snow, medium, language = "de", fontScale = 2f)
  @Test fun memoriesLargeLargestFont() = picture("memories-large-font-200", snow, large, language = "de", fontScale = 2f)

  private companion object {
    val THUMBS = arrayOf(
      intArrayOf(Color.rgb(230, 240, 250), Color.rgb(140, 170, 200)), intArrayOf(Color.rgb(250, 200, 120), Color.rgb(120, 60, 40)),
      intArrayOf(Color.rgb(250, 220, 230), Color.rgb(200, 110, 140)), intArrayOf(Color.rgb(170, 220, 230), Color.rgb(30, 90, 120)),
    )
  }
}
