package de.opennoodle.gallery.app

import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
