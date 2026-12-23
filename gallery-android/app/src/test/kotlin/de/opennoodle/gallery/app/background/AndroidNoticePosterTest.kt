package de.opennoodle.gallery.app.background

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.notifications.GalleryRow
import de.opennoodle.gallery.core.rest.notifications.Notice
import de.opennoodle.gallery.core.rest.notifications.NoticeKind
import de.opennoodle.gallery.core.rest.notifications.NoticeTarget
import de.opennoodle.gallery.feature.notifications.NoticeChannels
import de.opennoodle.gallery.ui.design.strings.AppLocale
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.util.UUID

/** How Gallery's notifications look on Android (`specs/2026-12-14-mobile-notifications-design.md`, "Delivering (phones)"). */
@RunWith(AndroidJUnit4::class)
class AndroidNoticePosterTest {
  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val strings = StringsLoader(context).load(AppLocale("en"))
  private val poster = AndroidNoticePoster(context) { strings }
  private val manager = context.getSystemService(NotificationManager::class.java)
  private val family = RemoteId.parse(UUID(1, 1).toString())!!

  private fun row(i: Long, actor: String, count: Int) =
    GalleryRow(RemoteId.parse(UUID(2, i).toString())!!, i * 1_000, "$actor added $count photos", null, NoticeTarget.SpaceAssets(family, "Family", listOf(actor), 1, count))

  private fun shown() = shadowOf(manager).activeNotifications.filter { it.id == AndroidNoticePoster.ID }

  @Test
  fun `one channel per kind, each named for it`() {
    poster.channels()
    assertEquals(
      listOf("New photos in a space", "Invited to a space", "New memory", "Cleanup reminder", "Notifications"),
      (NoticeKind.entries.map(NoticeChannels::of) + NoticeChannels.SUMMARY).map { manager.getNotificationChannel(it).name.toString() },
    )
  }

  @Test
  fun `a space's notification names nobody on a locked screen, and offers to turn off or mute`() {
    poster.post(Notice("space:$family", listOf(row(1, "Anna", 23))))
    val posted = shown().single()
    val notification = posted.notification
    assertEquals("space:$family", posted.tag)
    assertEquals(NoticeChannels.of(NoticeKind.SpaceNewAssets), notification.channelId)
    assertEquals("Anna added 23 photos to Family", notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
    assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
    val public = notification.publicVersion
    assertEquals("New photos in a space", public.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
    assertEquals(null, public.extras.getCharSequence(Notification.EXTRA_TEXT))
    assertEquals(listOf("Turn off", "Mute for a week"), notification.actions.map { it.title.toString() })
    assertNotNull(notification.contentIntent)
    assertNotNull(notification.deleteIntent)
  }

  @Test
  fun `the same space is one notification, updated without a sound, and all go at sign-out`() {
    poster.post(Notice("space:$family", listOf(row(1, "Anna", 23))))
    poster.post(Notice("space:$family", listOf(row(1, "Anna", 23), row(2, "Tom", 17)), update = true))
    val posted = shown().single().notification
    assertEquals("Tom and 1 other added 40 photos to Family", posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
    assertEquals("an update makes no sound", true, posted.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
    poster.post(Notice("cleanup:x", listOf(GalleryRow(RemoteId.parse(UUID(3, 1).toString())!!, 1, "", null, NoticeTarget.Cleanup(12)))))
    assertEquals(2, shown().size)
    poster.withdraw("cleanup:x")
    assertEquals(listOf("space:$family"), shown().map { it.tag })
    poster.withdrawAll()
    assertEquals(0, shown().size)
  }
}
