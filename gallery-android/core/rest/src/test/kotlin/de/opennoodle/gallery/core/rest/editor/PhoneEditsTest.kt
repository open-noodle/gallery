package de.opennoodle.gallery.core.rest.editor

import de.opennoodle.gallery.core.model.AppError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException

/** A session for a photo of this phone: every tool but Portrait, one copy of the whole draft, and failures that are the phone's. */
class PhoneEditsTest {
  private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
  private val copied = mutableListOf<EditDraft>()
  private var failing: Exception? = null
  private var unreadable: Exception? = null

  private fun session(kept: EditSession.Kept? = null) =
    PhoneEdits({ unreadable?.let { throw it } ?: PhotoSize(400, 300) }, { draft -> failing?.let { throw it }; copied += draft }).session(scope, kept)

  private val EditSession.ready get() = state.value as EditorState.Ready

  @After fun end() = scope.cancel()

  @Test
  fun `it opens without edits, with looks and straightening`() {
    val ready = session().ready
    assertEquals(EditTools(transforms = true, adjust = true), ready.tools)
    assertEquals(AdjustSupport(looks = true, straighten = true), ready.support)
    assertEquals(PhotoSize(400, 300), ready.size)
    assertFalse(ready.hasChanges || ready.transformsLocked)
  }

  @Test
  fun `everything is copied at once, and an undone change is none`() = runBlocking {
    val session = session()
    session.change(session.ready.draft.turned(1))
    session.undo()
    assertFalse(session.ready.hasChanges)
    val draft = session.ready.draft.coloured(Adjust(warmth = 20.0, straighten = 0.0)).turned(1).cropped(CropBox(0.0, 0.0, .5, 1.0))
    session.change(draft)
    assertNull(session.save())
    assertEquals(listOf(draft), copied)
    assertEquals(EditorState.Saved, session.state.value)
  }

  @Test
  fun `a reset photo has nothing to save`() {
    val session = session()
    session.change(session.ready.draft.turned(2))
    session.reset()
    assertFalse(session.ready.hasChanges)
  }

  @Test
  fun `a failure keeps the draft and is never the server's`() = runBlocking {
    val session = session()
    session.change(session.ready.draft.turned(1))
    failing = IOException("write failed: ENOSPC (No space left on device)")
    assertEquals(AppError.DeviceFull, session.save())
    assertTrue(session.ready.hasChanges && !session.ready.saving)
    failing = FileNotFoundException("gone")
    assertTrue(session.save() is AppError.Bug)
    failing = null
    assertNull(session.save())
    assertEquals(1, copied.size)
  }

  @Test
  fun `a file that could not be read is read again when asked`() {
    unreadable = FileNotFoundException("the volume is gone")
    val session = session()
    assertTrue((session.state.value as EditorState.Failed).error is AppError.Bug)
    unreadable = null
    session.load()
    assertEquals(PhotoSize(400, 300), session.ready.size)
  }

  @Test
  fun `after the process ended it shows what it showed`() {
    val first = session()
    first.change(first.ready.draft.turned(1))
    val again = session(EditSession.restore(EditSession.write(first.keep()!!)!!))
    assertEquals(1, again.ready.draft.transform.orientation.quarterTurns)
    again.undo()
    assertFalse(again.ready.hasChanges)
  }
}
