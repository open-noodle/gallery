package de.opennoodle.gallery.feature.backup

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric

/** Each problem leads to the page that puts it right. */
@RunWith(AndroidJUnit4::class)
class SettingsLinksTest {
  private val name = "de.opennoodle.gallery.preview"

  @Test
  fun `the pages are Android's own`() {
    val app = SettingsLinks.app(name)
    assertEquals("android.settings.APPLICATION_DETAILS_SETTINGS" to "package:$name", app.action to "${app.data}")
    assertEquals("android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS", SettingsLinks.battery().action)
    assertEquals("android.os.storage.action.MANAGE_STORAGE", SettingsLinks.storage().action)
    val notifications = SettingsLinks.notifications(name)
    assertEquals("android.settings.APP_NOTIFICATION_SETTINGS" to name, notifications.action to notifications.getStringExtra("android.provider.extra.APP_PACKAGE"))
    for (channel in NoticeChannel.entries) {
      val page = SettingsLinks.channel(name, channel)
      assertEquals(
        listOf("android.settings.CHANNEL_NOTIFICATION_SETTINGS", name, channel.id),
        listOf(page.action, page.getStringExtra("android.provider.extra.APP_PACKAGE"), page.getStringExtra("android.provider.extra.CHANNEL_ID")),
      )
    }
  }

  @Test
  fun `the channels never change their names`() {
    assertEquals(listOf("backup.progress", "backup.problems", "backup.completed"), NoticeChannel.entries.map { it.id })
  }

  class Phone : Activity() {
    val asked = ArrayList<String?>()
    var missing: String? = null

    override fun startActivity(intent: Intent, options: Bundle?) {
      asked += intent.action
      if (intent.action == missing) throw ActivityNotFoundException()
    }

    override fun startActivity(intent: Intent) = startActivity(intent, null)
  }

  @Test
  fun `a phone without a page shows the app's own`() {
    val phone = Robolectric.buildActivity(Phone::class.java).get()
    phone.missing = SettingsLinks.battery().action
    phone.openSettings(SettingsLinks.battery())
    assertEquals(listOf(SettingsLinks.battery().action, SettingsLinks.app(name).action), phone.asked)
    phone.asked.clear()
    phone.missing = SettingsLinks.app(name).action
    phone.openSettings(SettingsLinks.app(name))
    assertTrue("nothing to show and nothing to break", phone.asked.isNotEmpty())
  }
}
