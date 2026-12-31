package de.opennoodle.gallery.app

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.rest.editor.EditTools
import de.opennoodle.gallery.core.rest.editor.EditorServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

/** What the server said about photos of others, which decides whether they have Edit. */
@OptIn(ExperimentalCoroutinesApi::class)
class EditRightsTest {
  private val photo = RemoteId(1, 1)
  private var account: AccountKey? = AccountKey(RemoteId(2, 2), "here")
  private val asked = ArrayList<RemoteId>()
  private var answer: suspend () -> Boolean = { true }
  private val time = TestCoroutineScheduler()
  private val rights = EditRights(CoroutineScope(UnconfinedTestDispatcher(time)), { account }) {
    asked += it
    answer()
  }

  @Test
  fun `no until the server said yes, and asked about once`() {
    val said = CompletableDeferred<Boolean>()
    answer = { said.await() }
    assertFalse(rights.mayEdit(photo))
    assertFalse(rights.mayEdit(photo))
    said.complete(true)
    assertTrue(rights.mayEdit(photo))
    assertEquals(listOf(photo), asked)
  }

  @Test
  fun `a no stays one for a minute, then the role may have changed`() {
    answer = { false }
    assertFalse(rights.mayEdit(photo))
    time.advanceTimeBy(59.seconds)
    assertFalse(rights.mayEdit(photo))
    assertEquals(listOf(photo), asked)
    time.advanceTimeBy(2.seconds)
    answer = { true }
    rights.mayEdit(photo)
    assertTrue(rights.mayEdit(photo))
    assertEquals(2, asked.size)
  }

  @Test
  fun `a failure is no answer, and is asked again`() {
    answer = { throw AppException(AppError.Unreachable) }
    assertFalse(rights.mayEdit(photo))
    answer = { true }
    rights.mayEdit(photo)
    assertTrue(rights.mayEdit(photo))
    assertEquals(2, asked.size)
  }

  @Test
  fun `nothing is asked without a connection, and an answer is one account's`() {
    val mine = account
    account = null
    assertFalse(rights.mayEdit(photo))
    assertEquals(emptyList<RemoteId>(), asked)
    account = mine
    rights.mayEdit(photo)
    assertTrue(rights.mayEdit(photo))
    account = AccountKey(RemoteId(3, 3), "here")
    answer = { false }
    assertFalse(rights.mayEdit(photo))
    assertEquals(2, asked.size)
  }

  @Test
  fun `somebody else's photo has the editor once the server said yes, and not before nor after a no`() {
    val server = EditorServer(transforms = true, adjust = true, othersPhotos = true)
    val said = CompletableDeferred<Boolean>()
    answer = { said.await() }
    assertNull("not answered", rights.tools(details(), me, server))
    said.complete(true)
    assertEquals(EditTools(transforms = true, adjust = true), rights.tools(details(), me, server))

    val other = RemoteId(1, 2)
    answer = { false }
    repeat(2) { assertNull("no", rights.tools(details(other), me, server)) }
    assertEquals(listOf(photo, other), asked)
  }

  @Test
  fun `nobody is asked about one's own photo, nor where a yes would give nothing`() {
    val server = EditorServer(transforms = true, othersPhotos = true)
    assertEquals(EditTools(transforms = true), rights.tools(details(owner = me), me, server))
    assertNull("a server that cannot say", rights.tools(details(), me, EditorServer(transforms = true)))
    assertNull("a video, no trims", rights.tools(details(kind = AssetKind.Video), me, server))
    assertEquals(emptyList<RemoteId>(), asked)
  }

  private val me = RemoteId(2, 2)

  private fun details(id: RemoteId = photo, owner: RemoteId = RemoteId(3, 3), kind: AssetKind = AssetKind.Image) = AssetDetails(
    AssetRef(RowKey(0, 1), id, null), owner, kind, "IMG_1.jpg", 0, null, 100, 100, null, false, false, null, false, false, AssetVisibility.Timeline,
    null, null, null, null, null, null, 0,
  )
}
