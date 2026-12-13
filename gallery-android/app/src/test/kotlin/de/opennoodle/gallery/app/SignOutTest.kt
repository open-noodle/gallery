package de.opennoodle.gallery.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.app.background.CHANNEL
import de.opennoodle.gallery.app.background.TaskNotices
import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.api.TaskId
import de.opennoodle.gallery.core.api.TaskKind
import de.opennoodle.gallery.core.api.TaskProgress
import de.opennoodle.gallery.core.api.TaskProgressStore
import de.opennoodle.gallery.core.api.TaskState
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** What is made after the sessions is cleared at their end like the rest, before the next account can sign in. */
@RunWith(AndroidJUnit4::class)
class SignOutTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val manager = app.getSystemService(NotificationManager::class.java)
  private val account = AccountKey(RemoteId(1, 1), "a")

  @Test
  fun `every part runs even when one fails, and the end fails with the first`() {
    val ran = mutableListOf<Int>()
    val later = SessionEndLater()
    later += { ran += 1 }
    later += { error("one") }
    later += { ran += 3 }
    later += { error("another") }
    val failure = runCatching { runBlocking { later.onEnd(account, SessionEnd.SignedOut) } }.exceptionOrNull()
    assertEquals(listOf(1, 3), ran)
    assertEquals("one", failure?.message)
  }

  @Test
  fun `what was told of a task, with its file name, is gone and is not told again`() {
    val strings = StringsLoader(app).load(app.resources.configuration)
    val tasks = TaskProgressStore()
    val notices = TaskNotices(app, { strings }, tasks)
    val scope = CoroutineScope(SupervisorJob())
    manager.createNotificationChannel(NotificationChannel("other", "other", NotificationManager.IMPORTANCE_LOW))
    manager.notify(7, NotificationCompat.Builder(app, "other").setSmallIcon(android.R.drawable.ic_dialog_info).build())
    try {
      notices.follow(scope)
      tasks.put(TaskProgress(TaskId(TaskKind.Download, "d"), "alice-at-the-beach.jpg", TaskState.Running(1, 4)))
      waitFor { ofTasks() == 1 }
      tasks.clear()
      notices.clear()
      assertEquals(0, ofTasks())
      // The one that follows the store does not bring it back.
      Thread.sleep(1_500)
      assertEquals(0, ofTasks())
      assertTrue("another channel's is not ours", manager.activeNotifications.any { it.id == 7 })
    } finally {
      scope.cancel()
    }
  }

  private fun ofTasks() = manager.activeNotifications.count { it.notification.channelId == CHANNEL }

  private fun waitFor(done: () -> Boolean) {
    repeat(500) { if (done()) return else Thread.sleep(10) }
    assertTrue("in time", done())
  }
}
