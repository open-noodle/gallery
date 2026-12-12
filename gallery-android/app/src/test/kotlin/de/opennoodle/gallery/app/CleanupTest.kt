package de.opennoodle.gallery.app

import de.opennoodle.gallery.core.api.AssetMutationsPort
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.rest.cleanup.ServerKind
import de.opennoodle.gallery.core.rest.connect.ServerFacts
import de.opennoodle.gallery.core.rest.connect.ServerFeatures
import de.opennoodle.gallery.core.rest.connect.ServerVersion
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CleanupTest {
  private class Mutations(private val error: AppError? = null) : AssetMutationsPort {
    val started = mutableListOf<Mutation>()
    override fun start(mutation: Mutation): Deferred<MutationResult> {
      started += mutation
      return CompletableDeferred(if (error == null) MutationResult(mutation.assets) else MutationResult(emptyList(), error = error))
    }

    override suspend fun setProfilePicture(png: ByteArray): AppError? = null
  }

  private val a = RemoteId(1, 1)
  private val b = RemoteId(1, 2)

  @Test
  fun `the trash's undo and a burst's stack go through the selection's mutations, and nothing deletes a file of this phone`() = runBlocking {
    val mutations = Mutations()
    var synced = 0
    val actions = MutationCleanupActions(mutations) { synced++ }
    assertNull(actions.restore(listOf(a, b)))
    assertNull(actions.stack(listOf(b, a)))
    actions.changed()
    assertEquals(listOf(Mutation.Restore(listOf(a, b)), Mutation.Stack(listOf(b, a))), mutations.started)
    assertTrue(mutations.started.none { it is Mutation.Trash || it is Mutation.DeleteForever })
    assertEquals(1, synced)
    assertEquals(AppError.Offline, MutationCleanupActions(Mutations(AppError.Offline)) {}.restore(listOf(a)))
  }

  @Test
  fun `the server's kind, declared types first, then a fork version, and nothing while unknown`() {
    fun facts(version: ServerVersion?, types: Set<String>?) = ServerFacts(version, ServerFeatures(syncRequestTypes = types))
    assertEquals(ServerKind.Gallery, cleanupKind(facts(ServerVersion(5, 11, 1), setOf("SharedSpacesV1", "AssetsV1"))))
    assertEquals(ServerKind.Gallery, cleanupKind(facts(ServerVersion(5, 2, 0), null)))
    assertEquals(ServerKind.Stock, cleanupKind(facts(ServerVersion(3, 4, 2), setOf("AssetsV1"))))
    assertEquals(ServerKind.Unknown, cleanupKind(facts(null, null)))
  }

  @Test
  fun `the next day takes the place of the one finished, so back never walks through a chain of days`() {
    val start = Navigation().push(Route.Cleanup).push(Route.CleanupRewind(815))
    val next = leaveAndPush(start, Route.CleanupRewind(815), Route.CleanupRewind(816))
    assertEquals(listOf(Route.Cleanup, Route.CleanupRewind(816)), next.pages.map { it.route })
    assertEquals(listOf(Route.Cleanup), next.back()!!.pages.map { it.route })
  }

  @Test
  fun `the cleanup pages are pages that links may open`() {
    assertTrue(Registry.canOpen(Route.Cleanup))
    assertTrue(Registry.canOpen(Route.CleanupQueue("bursts")))
    assertTrue(Registry.canOpen(Route.CleanupYear(8)))
  }
}
