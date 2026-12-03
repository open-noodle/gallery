package de.opennoodle.gallery.core.rest.folders

import de.opennoodle.gallery.core.api.FolderOrder
import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.ServerCache
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerList
import de.opennoodle.gallery.core.api.ServerLists
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.folderTree
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.patient
import de.opennoodle.gallery.testing.ContractDispatcher
import de.opennoodle.gallery.testing.ContractFixtures
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File

/**
 * The folders view against what three real servers answered (`tools/record_folders.py`): the current Gallery, an older one and stock
 * Immich. All three have it; on Gallery a space brings the folders of its photos.
 */
@RunWith(Parameterized::class)
class FolderContractTest(private val server: String) {
  private class Cache : ServerCache {
    private val kept = HashMap<String, String>()
    override suspend fun read(account: AccountKey, key: String) = kept[key]
    override suspend fun write(account: AccountKey, key: String, value: String) {
      kept[key] = value
    }

    override suspend fun clear(account: AccountKey) = kept.clear()
  }

  private class Sessions(session: Session) : SessionPort {
    override val state = MutableStateFlow<SessionState>(SessionState.Active(session))
    override suspend fun signIn(account: AccountKey, secret: SessionSecret) = error("")
    override suspend fun signOut() = error("")
    override suspend fun onUnauthorized(session: Session, fromVerifiedServer: Boolean) = error("")
    override suspend fun <T> run(session: Session, work: suspend () -> T, commit: suspend (T) -> Unit): Outcome {
      commit(work())
      return Outcome.Committed
    }
  }

  private val fixtures = File(System.getProperty("gallery.contracts"), "folders/$server")
  private val world = Json.parseToJsonElement(File(fixtures, "world.json").readText()).jsonObject
  private val me = RemoteId.parse(world.getValue("me").jsonPrimitive.content)!!
  private val mine = world.getValue("mine").jsonArray.map { RemoteId.parse(it.jsonPrimitive.content)!! }
  private val folder = world.getValue("folder").jsonPrimitive.content
  private val paths = world.getValue("paths").jsonArray.map { it.jsonPrimitive.content }

  private fun asking(vararg only: String, block: suspend (LiveFolderLists) -> Unit) = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val web = MockWebServer()
    val contract = ContractDispatcher(ContractFixtures.load(fixtures) { it.drop(4) in only }, once = true)
    web.dispatcher = contract
    web.start()
    val registry = ServerLists(scope, Sessions(Session(AccountKey(me, "here"), 1)), MutableStateFlow(ServerLink("x", ServerState.Reachable)), Cache())
    try {
      block(LiveFolderLists(registry) { HttpTransport(OkHttpClient().patient(), { web.url("/api") }) })
      assertEquals(emptyList<String>(), contract.unmatched)
      assertEquals("every answer was asked for", only.size, contract.served.size)
    } finally {
      scope.cancel()
      web.close()
    }
  }

  private suspend fun <T> ServerList<T>.read(): T {
    assertNull(refresh())
    return state.value.value!!
  }

  @Test
  fun `the folders are those of the viewer's photos, absolute on the disk`() = asking("paths") { lists ->
    val listed = lists.paths.read()
    assertEquals(paths, listed)
    val tree = folderTree(listed, FolderOrder.Ascending)
    assertEquals(listOf("data"), tree.children.map { it.name })
    assertTrue(tree.find(folder)!!.hasPhotos)
  }

  @Test
  fun `a folder holds the photos lying in it, asked for as the tree names it`() = asking("photos") { lists ->
    val tree = folderTree(paths, FolderOrder.Ascending)
    assertEquals(listOf(mine[0]), lists.photos(tree.find(folder)!!.serverPath).read())
  }

  @Test
  fun `a folder above, the root, one that is not there and a stranger's hold none`() =
    asking("photos-of-a-parent", "photos-of-the-root", "photos-of-nothing", "photos-of-a-stranger") { lists ->
      val tree = folderTree(paths, FolderOrder.Ascending)
      assertEquals(emptyList<RemoteId>(), lists.photos(tree.find(folder)!!.crumbs.dropLast(1).last().serverPath).read())
      assertEquals(emptyList<RemoteId>(), lists.photos(tree.serverPath).read())
      assertEquals(emptyList<RemoteId>(), lists.photos("no/such/folder").read())
      val bens = world.getValue("bens").jsonPrimitive.content
      val strangers = File(fixtures, "008-photos-of-a-stranger.json").readText()
      assertTrue(bens !in strangers)
      assertEquals(emptyList<RemoteId>(), lists.photos(Json.parseToJsonElement(strangers).jsonObject.getValue("request").jsonObject.getValue("query").jsonObject.getValue("path").jsonPrimitive.content).read())
    }

  @Test
  fun `archived and trashed photos leave their folders, and a space brings its own on Gallery`() =
    asking("paths-archived", "paths-trashed", "paths-with-a-space") { lists ->
      assertEquals(1, lists.paths.read().size)
      assertEquals(emptyList<String>(), lists.paths.read())
      val spaced = lists.paths.read()
      if (server == "immich") assertEquals(emptyList<String>(), spaced)
      else assertEquals("ben's photo, in a space of his that the viewer is in", 1, spaced.size)
    }

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun servers() = listOf("gallery", "old", "immich")
  }
}
