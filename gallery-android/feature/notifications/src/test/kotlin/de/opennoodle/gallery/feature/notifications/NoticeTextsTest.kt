package de.opennoodle.gallery.feature.notifications

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.notifications.GalleryRow
import de.opennoodle.gallery.core.rest.notifications.Notice
import de.opennoodle.gallery.core.rest.notifications.NoticeTarget
import de.opennoodle.gallery.ui.design.strings.AppLocale
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** What a notification says, in the app's language, from the row's data: never a file's name, and nothing private on a locked screen. */
@RunWith(AndroidJUnit4::class)
class NoticeTextsTest {
  private val strings = StringsLoader(ApplicationProvider.getApplicationContext()).load(AppLocale("en"))
  private var next = 0L
  private fun id() = RemoteId.parse(UUID(4, ++next).toString())!!
  private val family = id()

  private fun space(at: Long, count: Int, vararg actors: String, actorCount: Int = actors.size) =
    GalleryRow(id(), at, "English", null, NoticeTarget.SpaceAssets(family, "Family", actors.toList(), actorCount, count))

  @Test
  fun `a space's rows sum their photos and name the newest actor`() {
    val one = strings.noticeText(Notice("space:$family", listOf(space(1, 23, "Anna"))))
    assertEquals("Family", one.title)
    assertEquals("Anna added 23 photos to Family", one.text)
    assertEquals("New photos in a space", one.publicTitle)
    val two = strings.noticeText(Notice("space:$family", listOf(space(1, 23, "Anna"), space(2, 17, "Tom"))))
    assertEquals("Tom and 1 other added 40 photos to Family", two.text)
    val many = strings.noticeText(Notice("space:$family", listOf(space(1, 2, "Anna", "Tom", "Eve", actorCount = 5))))
    assertEquals("Anna and 4 others added 2 photos to Family", many.text)
  }

  @Test
  fun `invitations, memories, cleanup and the summary`() {
    val invite = strings.noticeText(Notice("invite:x", listOf(GalleryRow(id(), 1, "English", null, NoticeTarget.Invite(family, "Family", "Anna")))))
    assertEquals("Anna invited you to Family", invite.text)
    assertEquals("You were invited to a space", invite.publicTitle)
    val memory = strings.noticeText(Notice("memory:x", listOf(GalleryRow(id(), 1, "English", null, NoticeTarget.Memory(id(), "on_this_day", 3, 12)))))
    assertEquals("New memory", memory.title)
    assertEquals("3 years ago today: 12 photos", memory.text)
    val birthday = strings.noticeText(Notice("memory:x", listOf(GalleryRow(id(), 1, "English", null, NoticeTarget.Memory(id(), "birthday", null, 4)))))
    assertFalse("a birthday comes early: never today", birthday.text.contains("today"))
    val cleanup = strings.noticeText(Notice("cleanup:x", listOf(GalleryRow(id(), 1, "English", null, NoticeTarget.Cleanup(12)))))
    assertEquals("12 new photos to tidy up", cleanup.text)
    assertEquals("Photos to tidy up", cleanup.publicTitle)
    val summary = strings.noticeText(Notice("summary", List(7) { space(1, 1, "Anna") }, summary = true))
    assertEquals("You have 7 updates", summary.text)
  }

  @Test
  fun `without a name the server's English is said`() {
    val text = strings.noticeText(Notice("space:$family", listOf(space(1, 3))))
    assertEquals("English", text.text)
  }
}
