package de.opennoodle.gallery.core.rest.notifications

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What is kept of an account's notifications outlives the process, and what cannot be read is nothing kept. */
class FileNoticeStoreTest {
  @get:Rule val folder = TemporaryFolder()

  @Test
  fun `kept across instances, cleared for good, and a broken file is an empty one`() = runBlocking {
    val file = folder.root.resolve("account/notices.json")
    FileNoticeStore(file).change { it.copy(registeredAt = 5, posted = mapOf("summary" to setOf("a")), outbox = setOf("b")) }
    assertEquals(NoticeState(5, mapOf("summary" to setOf("a")), setOf("b")), FileNoticeStore(file).read())
    FileNoticeStore(file).clear()
    assertFalse(file.exists())
    assertEquals(NoticeState(), FileNoticeStore(file).read())
    file.parentFile.mkdirs()
    file.writeText("{not json")
    assertEquals(NoticeState(), FileNoticeStore(file).read())
  }
}
