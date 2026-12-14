package de.opennoodle.gallery.app

import android.Manifest
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.app.background.AndroidNoticePoster
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.notifications.Delivery
import de.opennoodle.gallery.core.rest.notifications.GalleryRow
import de.opennoodle.gallery.core.rest.notifications.Notice
import de.opennoodle.gallery.core.rest.notifications.NoticeTarget
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.UUID

/**
 * Android takes a notification in after `notify` has returned, on a thread of its own, and a cancel likewise: what a test reads at once
 * may not be there yet. Many at once make that certain, which is what the test of Gallery's notifications met by chance, once in ten.
 */
class NoticeShadeOnDeviceTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val shade = NoticeShade(context)
  private val poster = AndroidNoticePoster(context) { de.opennoodle.gallery.ui.design.strings.StringsLoader(context).load(de.opennoodle.gallery.ui.design.strings.AppLocale("en")) }

  private fun cleanup(i: Long) = Notice(
    "cleanup:${UUID(4, i)}", listOf(GalleryRow(RemoteId.parse(UUID(4, i).toString())!!, System.currentTimeMillis(), "", null, NoticeTarget.Cleanup(i.toInt()))),
  )

  @Before
  fun allow() {
    if (Build.VERSION.SDK_INT >= 33) InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
  }

  @After
  fun clear() {
    poster.withdrawAll()
  }

  @Test
  fun what_was_posted_and_withdrawn_is_what_the_test_reads() {
    for (round in 1..5) {
      val notices = (1L..20L).map { cleanup(round * 100 + it) }
      notices.forEach(poster::post)
      assertEquals("round $round", notices.map { it.tag }.toSet(), shade.seen().map { it.tag }.toSet())
      notices.drop(10).forEach { poster.withdraw(it.tag) }
      assertEquals("round $round", notices.take(10).map { it.tag }.toSet(), shade.seen().map { it.tag }.toSet())
      poster.withdrawAll()
      assertEquals("round $round", emptySet<String>(), shade.seen().map { it.tag }.toSet())
    }
  }

  @Test
  fun a_row_as_old_as_any_that_is_posted_still_shows() {
    val old = System.currentTimeMillis() - Delivery.FRESH + 60_000
    val notice = Notice("cleanup:old", listOf(GalleryRow(RemoteId.parse(UUID(5, 1).toString())!!, old, "", null, NoticeTarget.Cleanup(3))))
    poster.post(notice)
    assertEquals(listOf("cleanup:old"), shade.seen().map { it.tag })
  }
}
