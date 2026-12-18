package de.opennoodle.gallery.feature.widget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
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
import de.opennoodle.gallery.feature.widget.StatusData.NOW
import de.opennoodle.gallery.feature.widget.StatusData.source
import de.opennoodle.gallery.ui.design.strings.AppLocale
import de.opennoodle.gallery.ui.design.strings.Strings
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import de.opennoodle.gallery.ui.design.theme.ColorPreset
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.TimeZone

/** The Space pulse, Backup, mosaic, person, Birthdays and Quick actions widgets as a launcher draws them, each size and state, in light, dark, right to left and the largest type. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w800dp-h800dp-xhdpi")
class StatusPicturesTest {
  private val small = DpSize(110.dp, 110.dp)
  private val medium = DpSize(330.dp, 150.dp)
  private val large = DpSize(330.dp, 330.dp)

  @Before
  fun zone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

  @OptIn(ExperimentalGlanceRemoteViewsApi::class, ExperimentalRoborazziApi::class)
  private fun picture(name: String, size: DpSize, dark: Boolean = false, language: String = "en", fontScale: Float = 1f, content: @Composable (Strings) -> Unit) {
    RuntimeEnvironment.setQualifiers("+$language-${if (language == "ar") "ldrtl" else "ldltr"}-${if (dark) "night" else "notnight"}")
    RuntimeEnvironment.setFontScale(fontScale)
    val activity = Robolectric.buildActivity(Activity::class.java).apply { get().setTheme(android.R.style.Theme_Material_Light_NoActionBar) }.setup().get()
    val context: Context = activity
    activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
    val strings = StringsLoader(context).load(AppLocale(language))
    val views = runBlocking { GlanceRemoteViews().compose(context, size) { content(strings) }.remoteViews }
    val density = activity.resources.displayMetrics.density
    val frame = FrameLayout(activity)
    frame.layoutDirection = if (language == "ar") View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
    val drawn = views.apply(context, frame)
    frame.addView(drawn, FrameLayout.LayoutParams((size.width.value * density).toInt(), (size.height.value * density).toInt()))
    activity.setContentView(frame, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
    Shadows.shadowOf(Looper.getMainLooper()).idle()
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    drawn.captureRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
  }

  private val open = actionStartActivity(Intent("open").setClassName("app", "Main"))

  private fun pulse(name: String, source: WidgetSource, size: DpSize, dark: Boolean = false, language: String = "en", fontScale: Float = 1f, contents: ShelfContents = StatusData.spaces) =
    picture(name, size, dark, language, fontScale) { strings ->
      val family = WidgetRefresher.familyOf(size.width.value.toInt(), size.height.value.toInt())
      PulseContent(StatusData.pulse(source, family, contents), strings, widgetColors(ColorPreset.Indigo), NOW, StatusData.pictures()) { open }
    }

  private fun backup(name: String, backup: ShelfBackup?, size: DpSize, dark: Boolean = false, language: String = "en", fontScale: Float = 1f) =
    picture(name, size, dark, language, fontScale) { strings ->
      val family = WidgetRefresher.familyOf(size.width.value.toInt(), size.height.value.toInt())
      BackupContent(StatusData.backup(backup, family), strings, widgetColors(ColorPreset.Indigo), NOW) { _, _ -> open }
    }

  private fun mosaic(name: String, source: WidgetSource?, size: DpSize, dark: Boolean = false, language: String = "en", fontScale: Float = 1f) =
    picture(name, size, dark, language, fontScale) { strings ->
      val family = WidgetRefresher.familyOf(size.width.value.toInt(), size.height.value.toInt())
      MosaicContent(MosaicData.plan(source, family), strings, widgetColors(ColorPreset.Indigo), NOW, MosaicData.pictures()) { open }
    }

  private fun person(name: String, source: WidgetSource?, size: DpSize, dark: Boolean = false, language: String = "en", fontScale: Float = 1f) =
    picture(name, size, dark, language, fontScale) { strings ->
      val family = WidgetRefresher.familyOf(size.width.value.toInt(), size.height.value.toInt())
      PersonContent(PersonData.plan(source, family), strings, widgetColors(ColorPreset.Indigo), NOW, PersonData.pictures(source, family)) { open }
    }

  private fun birthdays(name: String, size: DpSize, shown: ShelfContents = BirthdaysData.contents, dark: Boolean = false, language: String = "en", fontScale: Float = 1f) =
    picture(name, size, dark, language, fontScale) { strings ->
      val family = WidgetRefresher.familyOf(size.width.value.toInt(), size.height.value.toInt())
      BirthdaysContent(BirthdaysData.plan(family, shown), strings, widgetColors(ColorPreset.Indigo), NOW, BirthdaysData.faces()) { open }
    }

  private fun quick(name: String, size: DpSize, dark: Boolean = false, language: String = "en", fontScale: Float = 1f) =
    picture(name, size, dark, language, fontScale) { strings ->
      QuickContent(QuickPlanner.plan(WidgetRefresher.familyOf(size.width.value.toInt(), size.height.value.toInt())), strings, widgetColors(ColorPreset.Indigo)) { open }
    }

  private fun cleanup(name: String, size: DpSize, shown: ShelfCleanup? = CleanupData.full, dark: Boolean = false, language: String = "en", fontScale: Float = 1f, now: Long = CleanupData.NOW) =
    picture(name, size, dark, language, fontScale) { strings ->
      val family = WidgetRefresher.familyOf(size.width.value.toInt(), size.height.value.toInt())
      CleanupContent(CleanupData.plan(family, shown, now), strings, widgetColors(ColorPreset.Indigo), now, CleanupData.pictures()) { open }
    }

  private val family = StatusData.family.source
  private val all = WidgetSource.Spaces

  @Test fun pulseSmall() = pulse("pulse-small", family, small)
  @Test fun pulseSmallUpToDate() = pulse("pulse-small-up-to-date", StatusData.garden.source, small)
  @Test fun pulseSmallNewToYou() = pulse("pulse-small-new-to-you", StatusData.trip.source, small)
  @Test fun pulseSmallDark() = pulse("pulse-small-dark", family, small, dark = true)
  @Test fun pulseSmallLargestFont() = pulse("pulse-small-font-200", family, small, language = "de", fontScale = 2f)
  @Test fun pulseMedium() = pulse("pulse-medium", family, medium)
  @Test fun pulseMediumOnePhoto() = pulse("pulse-medium-one-photo", StatusData.climbing.source, medium)
  @Test fun pulseMediumNobody() = pulse("pulse-medium-nobody", StatusData.wedding.source, medium)
  @Test fun pulseMediumRightToLeft() = pulse("pulse-medium-rtl", family, medium, language = "ar")
  @Test fun pulseMediumLargestFont() = pulse("pulse-medium-font-200", family, medium, language = "de", fontScale = 2f)
  @Test fun pulseLargeOne() = pulse("pulse-large-space", family, large)
  @Test fun pulseLargeAll() = pulse("pulse-large-all", all, large)
  @Test fun pulseLargeAllDark() = pulse("pulse-large-all-dark", all, large, dark = true)
  @Test fun pulseLargeAllRightToLeft() = pulse("pulse-large-all-rtl", all, large, language = "ar")
  @Test fun pulseLargeAllLargestFont() = pulse("pulse-large-all-font-200", all, large, language = "de", fontScale = 2f)
  @Test fun pulseMissing() = pulse("pulse-missing", WidgetSource.Space(id(99)), medium, dark = true)

  @Test fun backupSmall() = backup("backup-small", StatusData.idle, small)
  @Test fun backupSmallDone() = backup("backup-small-done", StatusData.done, small)
  @Test fun backupSmallPaused() = backup("backup-small-paused", StatusData.paused, small)
  @Test fun backupSmallOff() = backup("backup-small-off", StatusData.off, small)
  @Test fun backupSmallDark() = backup("backup-small-dark", StatusData.paused, small, dark = true)
  @Test fun backupSmallLargestFont() = backup("backup-small-font-200", StatusData.idle, small, language = "de", fontScale = 2f)
  @Test fun backupMedium() = backup("backup-medium", StatusData.running, medium)
  @Test fun backupMediumFailed() = backup("backup-medium-failed", StatusData.failed, medium)
  @Test fun backupMediumOff() = backup("backup-medium-off", StatusData.off, medium)
  @Test fun backupMediumDark() = backup("backup-medium-dark", StatusData.idle, medium, dark = true)
  @Test fun backupMediumRightToLeft() = backup("backup-medium-rtl", StatusData.idle, medium, language = "ar")
  @Test fun backupMediumLargestFont() = backup("backup-medium-font-200", StatusData.idle, medium, language = "de", fontScale = 2f)
  @Test fun backupWaiting() = backup("backup-waiting", null, small)

  @Test fun mosaicSmall() = mosaic("mosaic-small", MosaicData.lisbon, small)
  @Test fun mosaicSmallSpace() = mosaic("mosaic-small-space", MosaicData.wedding, small)
  @Test fun mosaicSmallDark() = mosaic("mosaic-small-dark", MosaicData.lisbon, small, dark = true)
  @Test fun mosaicSmallLargestFont() = mosaic("mosaic-small-font-200", MosaicData.lisbon, small, language = "de", fontScale = 2f)
  @Test fun mosaicSmallEmpty() = mosaic("mosaic-small-empty", MosaicData.empty, small)
  @Test fun mosaicMedium() = mosaic("mosaic-medium", MosaicData.lisbon, medium)
  @Test fun mosaicMediumSpace() = mosaic("mosaic-medium-space", MosaicData.wedding, medium)
  @Test fun mosaicMediumDark() = mosaic("mosaic-medium-dark", MosaicData.wedding, medium, dark = true)
  @Test fun mosaicMediumRightToLeft() = mosaic("mosaic-medium-rtl", MosaicData.lisbon, medium, language = "ar")
  @Test fun mosaicMediumLargestFont() = mosaic("mosaic-medium-font-200", MosaicData.wedding, medium, language = "de", fontScale = 2f)
  @Test fun mosaicMediumFew() = mosaic("mosaic-medium-few", MosaicData.garden, medium)
  @Test fun mosaicLarge() = mosaic("mosaic-large", MosaicData.wedding, large)
  @Test fun mosaicLargeAlbum() = mosaic("mosaic-large-album", MosaicData.lisbon, large)
  @Test fun mosaicLargeDark() = mosaic("mosaic-large-dark", MosaicData.wedding, large, dark = true)
  @Test fun mosaicLargeRightToLeft() = mosaic("mosaic-large-rtl", MosaicData.wedding, large, language = "ar")
  @Test fun mosaicLargeLargestFont() = mosaic("mosaic-large-font-200", MosaicData.wedding, large, language = "de", fontScale = 2f)
  @Test fun mosaicLargeFew() = mosaic("mosaic-large-few", MosaicData.garden, large)
  @Test fun mosaicMissing() = mosaic("mosaic-missing", null, medium, dark = true)

  @Test fun personSmall() = person("person-small", PersonData.ana, small)
  @Test fun personSmallDark() = person("person-small-dark", PersonData.ana, small, dark = true)
  @Test fun personSmallRightToLeft() = person("person-small-rtl", PersonData.ana, small, language = "ar")
  @Test fun personSmallLargestFont() = person("person-small-font-200", PersonData.ana, small, language = "de", fontScale = 2f)
  @Test fun personSmallWithoutFace() = person("person-small-no-face", PersonData.ben, small)
  @Test fun personSmallBirthday() = person("person-small-birthday", PersonData.mia, small)
  @Test fun personSmallBirthdayRoomy() = person("person-small-birthday-roomy", PersonData.mia, DpSize(170.dp, 170.dp))
  @Test fun personSmallBirthdayDark() = person("person-small-birthday-dark", PersonData.mia, small, dark = true)
  @Test fun personSmallBirthdayRightToLeft() = person("person-small-birthday-rtl", PersonData.mia, small, language = "ar")
  @Test fun personSmallBirthdayLargestFont() = person("person-small-birthday-font-200", PersonData.mia, small, language = "de", fontScale = 2f)
  @Test fun personMedium() = person("person-medium", PersonData.mia, medium)
  @Test fun personMediumSpace() = person("person-medium-space", PersonData.ana, medium)
  @Test fun personMediumDark() = person("person-medium-dark", PersonData.mia, medium, dark = true)
  @Test fun personMediumRightToLeft() = person("person-medium-rtl", PersonData.mia, medium, language = "ar")
  @Test fun personMediumLargestFont() = person("person-medium-font-200", PersonData.mia, medium, language = "de", fontScale = 2f)
  @Test fun personMediumWithoutFace() = person("person-medium-no-face", PersonData.ben, medium)
  @Test fun personEmpty() = person("person-empty", PersonData.nobody, small)
  @Test fun personMissing() = person("person-missing", null, medium, dark = true)

  @Test fun birthdaysSmall() = birthdays("birthdays-small", small)
  @Test fun birthdaysSmallRoomy() = birthdays("birthdays-small-roomy", DpSize(170.dp, 170.dp))
  @Test fun birthdaysSmallDark() = birthdays("birthdays-small-dark", small, dark = true)
  @Test fun birthdaysSmallRightToLeft() = birthdays("birthdays-small-rtl", small, language = "ar")
  @Test fun birthdaysSmallLargestFont() = birthdays("birthdays-small-font-200", small, language = "de", fontScale = 2f)
  @Test fun birthdaysSmallQuiet() = birthdays("birthdays-small-quiet", small, BirthdaysData.quiet)
  @Test fun birthdaysSmallQuietLargestFont() = birthdays("birthdays-small-quiet-font-200", small, BirthdaysData.quiet, language = "de", fontScale = 2f)
  @Test fun birthdaysSmallNobody() = birthdays("birthdays-small-nobody", small, BirthdaysData.nobody, dark = true)
  @Test fun birthdaysMedium() = birthdays("birthdays-medium", medium)
  @Test fun birthdaysMediumDark() = birthdays("birthdays-medium-dark", medium, dark = true)
  @Test fun birthdaysMediumRightToLeft() = birthdays("birthdays-medium-rtl", medium, language = "ar")
  @Test fun birthdaysMediumLargestFont() = birthdays("birthdays-medium-font-200", medium, language = "de", fontScale = 2f)
  @Test fun birthdaysMediumLow() = birthdays("birthdays-medium-low", DpSize(250.dp, 110.dp))
  @Test fun birthdaysMediumQuiet() = birthdays("birthdays-medium-quiet", medium, BirthdaysData.quiet)
  @Test fun birthdaysLarge() = birthdays("birthdays-large", large)
  @Test fun birthdaysLargeDark() = birthdays("birthdays-large-dark", large, dark = true)
  @Test fun birthdaysLargeRightToLeft() = birthdays("birthdays-large-rtl", large, language = "ar")
  @Test fun birthdaysLargeLargestFont() = birthdays("birthdays-large-font-200", large, language = "de", fontScale = 2f)
  @Test fun birthdaysLargeNobody() = birthdays("birthdays-large-nobody", large, BirthdaysData.nobody)
  @Test fun birthdaysWaiting() = birthdays("birthdays-waiting", medium, BirthdaysData.unwritten, dark = true)
  @Test fun quickSmall() = quick("quick-small", small)
  @Test fun quickSmallRoomy() = quick("quick-small-roomy", DpSize(170.dp, 170.dp))
  @Test fun quickSmallRoomyDark() = quick("quick-small-roomy-dark", DpSize(170.dp, 170.dp), dark = true)
  @Test fun quickSmallRoomyRightToLeft() = quick("quick-small-roomy-rtl", DpSize(170.dp, 170.dp), language = "ar")
  @Test fun quickSmallRoomyLargestFont() = quick("quick-small-roomy-font-200", DpSize(170.dp, 170.dp), language = "de", fontScale = 2f)
  @Test fun quickSmallDark() = quick("quick-small-dark", small, dark = true)
  @Test fun quickSmallRightToLeft() = quick("quick-small-rtl", small, language = "ar")
  @Test fun quickSmallLargestFont() = quick("quick-small-font-200", small, language = "de", fontScale = 2f)
  @Test fun quickMedium() = quick("quick-medium", medium)
  @Test fun quickMediumLow() = quick("quick-medium-low", DpSize(250.dp, 110.dp))
  @Test fun quickMediumDark() = quick("quick-medium-dark", medium, dark = true)
  @Test fun quickMediumRightToLeft() = quick("quick-medium-rtl", medium, language = "ar")
  @Test fun quickMediumLargestFont() = quick("quick-medium-font-200", medium, language = "de", fontScale = 2f)
  @Test fun cleanupSmall() = cleanup("cleanup-small", small)
  @Test fun cleanupSmallRoomy() = cleanup("cleanup-small-roomy", DpSize(170.dp, 170.dp))
  @Test fun cleanupSmallRoomyDark() = cleanup("cleanup-small-roomy-dark", DpSize(170.dp, 170.dp), dark = true)
  @Test fun cleanupSmallRoomyRightToLeft() = cleanup("cleanup-small-roomy-rtl", DpSize(170.dp, 170.dp), language = "ar")
  @Test fun cleanupSmallDark() = cleanup("cleanup-small-dark", small, dark = true)
  @Test fun cleanupSmallRightToLeft() = cleanup("cleanup-small-rtl", small, language = "ar")
  @Test fun cleanupSmallLargestFont() = cleanup("cleanup-small-font-200", small, language = "de", fontScale = 2f)
  @Test fun cleanupSmallStale() = cleanup("cleanup-small-stale", small, now = CleanupData.NOW + 3 * CleanupData.DAY)
  @Test fun cleanupSmallNothing() = cleanup("cleanup-small-nothing", small, CleanupData.nothing)
  @Test fun cleanupMedium() = cleanup("cleanup-medium", medium)
  @Test fun cleanupMediumLow() = cleanup("cleanup-medium-low", DpSize(250.dp, 110.dp))
  @Test fun cleanupMediumDark() = cleanup("cleanup-medium-dark", medium, dark = true)
  @Test fun cleanupMediumRightToLeft() = cleanup("cleanup-medium-rtl", medium, language = "ar")
  @Test fun cleanupMediumLargestFont() = cleanup("cleanup-medium-font-200", medium, language = "de", fontScale = 2f)
  @Test fun cleanupMediumStale() = cleanup("cleanup-medium-stale", medium, now = CleanupData.NOW + 3 * CleanupData.DAY, dark = true)
  @Test fun cleanupMediumNothing() = cleanup("cleanup-medium-nothing", medium, CleanupData.nothing)
  @Test fun cleanupUnavailable() = cleanup("cleanup-unavailable", medium, CleanupData.full.copy(supported = false, queues = emptyList(), bytes = 0))
  @Test fun cleanupWaiting() = cleanup("cleanup-waiting", small, null, dark = true)
}
