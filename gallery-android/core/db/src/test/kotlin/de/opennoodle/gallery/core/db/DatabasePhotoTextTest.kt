package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.PhotoText
import de.opennoodle.gallery.core.model.AccountKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The text the server read in a photo, for the viewer's overlay: as the Flutter app reads it (`OcrRepository.get`), the visible
 * rows of one photo, and none of a locked one.
 */
class DatabasePhotoTextTest {
  private suspend fun World.text(name: String, account: AccountKey = session.account) = DatabaseCollections(db).photoText(account, id(name)).first()

  private suspend fun World.ocr(row: String, asset: String, text: String, visible: Boolean = true, x: Double = .1) = db.write {
    upsert(RemoteTable.AssetOcr, id(row), id(asset), x, .2, x + .3, .2, x + .3, .3, x, .3, .9, .8, text, visible)
  }

  @Test
  fun `the visible lines of the one photo, with their corners, in the order they came`() = world {
    asset("menu")
    asset("other")
    ocr("first", "menu", "Pizza", x = .5)
    ocr("hidden", "menu", "smudge", visible = false)
    ocr("second", "menu", "Pasta")
    ocr("elsewhere", "other", "Exit")
    assertEquals(
      listOf(PhotoText("Pizza", .5f, .2f, .8f, .2f, .8f, .3f, .5f, .3f), PhotoText("Pasta", .1f, .2f, .4f, .2f, .4f, .3f, .1f, .3f)),
      text("menu"),
    )
    assertEquals(listOf("Exit"), text("other").map { it.text })
  }

  @Test
  fun `a photo with no lines, only hidden ones, or not here has none`() = world {
    asset("blank")
    asset("smudged")
    ocr("hidden", "smudged", "smudge", visible = false)
    ocr("orphan", "never synced", "lost")
    assertEquals(emptyList<PhotoText>(), text("blank"))
    assertEquals(emptyList<PhotoText>(), text("smudged"))
    assertEquals(emptyList<PhotoText>(), text("never synced"))
  }

  @Test
  fun `nothing of a locked photo, and nothing for another sign-in`() = world {
    asset("secret", visibility = "locked")
    asset("menu")
    ocr("pin", "secret", "1234")
    ocr("dish", "menu", "Pizza")
    assertEquals(emptyList<PhotoText>(), text("secret"))
    assertEquals(emptyList<PhotoText>(), text("menu", AccountKey(id("someone else"), "here")))
  }

  @Test
  fun `while a reset sends everything again the lines stay, and a line sent again is there once`() = world {
    asset("menu")
    ocr("dish", "menu", "Pizza")
    db.write { beginReset() }
    // Marked as the last generation: not swept until the reset is complete, and shown until then.
    assertEquals(listOf("Pizza"), text("menu").map { it.text })
    ocr("dish", "menu", "Pizza")
    assertEquals(listOf("Pizza"), text("menu").map { it.text })
  }

  @Test
  fun `lines that sync brings are read again`() = world {
    asset("menu")
    coroutineScope {
      val seen = Channel<List<String>>(Channel.UNLIMITED)
      val job = launch(Dispatchers.Default) { DatabaseCollections(db).photoText(session.account, id("menu")).collect { seen.send(it.map(PhotoText::text)) } }
      assertEquals(emptyList<String>(), withTimeout(LONG) { seen.receive() })
      ocr("dish", "menu", "Pizza")
      assertEquals(listOf("Pizza"), withTimeout(LONG) { seen.receive() })
      job.cancelAndJoin()
    }
  }
}
