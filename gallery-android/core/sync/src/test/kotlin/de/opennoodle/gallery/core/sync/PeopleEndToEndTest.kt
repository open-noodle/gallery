package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.PeopleOrigin
import de.opennoodle.gallery.core.api.PeopleSort
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.UserPreferences
import de.opennoodle.gallery.core.api.comparePeople
import de.opennoodle.gallery.core.api.PeopleQuery
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.api.ServerLists
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.db.DatabaseTimelines
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.collections.LiveCollectionLists
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlin.random.Random

/**
 * People across every seam below the screens, against the servers of `tools/testserver.sh up`: synced, listed, edited where they
 * belong, streamed back, and their photos opened as a timeline. The people of a space are made by the current server alone.
 */
@RunWith(Parameterized::class)
class PeopleEndToEndTest(private val variant: String, port: Int) {
  @get:Rule val folder = TemporaryFolder()

  private val address = "http://127.0.0.1:${port + (System.getenv("GNA_PORT_OFFSET")?.toInt() ?: 0)}/api"

  @Before
  fun wanted() = assumeTrue(System.getenv("GNA_TESTSERVERS") != null)

  private val http = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()

  private inner class Api(val token: String?, val userId: String = "") {
    fun call(method: String, path: String, body: JsonElement? = null): JsonElement? {
      val content = body?.toString()?.toRequestBody("application/json".toMediaType()) ?: if (method in setOf("POST", "PUT", "PATCH")) "".toRequestBody() else null
      val request = Request.Builder().url("$address$path").method(method, content).header("x-gallery-app", "android").apply { token?.let { header("Authorization", "Bearer $it") } }
      http.newCall(request.build()).execute().use { response ->
        val text = response.body.string()
        check(response.isSuccessful) { "$method $path ${response.code} $text" }
        return if (text.isEmpty()) null else Json.parseToJsonElement(text)
      }
    }

    fun upload(name: String): String {
      val image = BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB)
      for (x in 0 until 64) for (y in 0 until 48) image.setRGB(x, y, Random.nextInt())
      val bytes = ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()
      val at = "2024-03-01T10:00:00.000Z"
      val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("deviceAssetId", name).addFormDataPart("deviceId", "e2e")
        .addFormDataPart("fileCreatedAt", at).addFormDataPart("fileModifiedAt", at)
        .addFormDataPart("assetData", "$name.jpg", bytes.toRequestBody("image/jpeg".toMediaType())).build()
      val request = Request.Builder().url("$address/assets").header("Authorization", "Bearer $token").post(form).build()
      return http.newCall(request).execute().use { Json.parseToJsonElement(it.body.string()).text("id") }
    }

    /** Somebody on [asset]. Returns them. */
    fun person(name: String, asset: String): String {
      val person = call("POST", "/people", json("name" to name)).text("id")
      call("POST", "/faces", json("assetId" to asset, "personId" to person, "x" to 1, "y" to 1, "width" to 20, "height" to 20, "imageWidth" to 64, "imageHeight" to 48))
      return person
    }
  }

  private fun JsonElement?.text(name: String) = this!!.jsonObject.getValue(name).jsonPrimitive.content
  private fun json(vararg values: Pair<String, Any?>) = SyncServerModel.data(*values)
  private fun id(text: String) = RemoteId.parse(text)!!

  private fun login(email: String): Api = Api(null).call("POST", "/auth/login", json("email" to email, "password" to "password")).let { Api(it.text("accessToken"), it.text("userId")) }
  private val admin by lazy { login("alice@test.local") }

  private fun newUser(name: String): Api {
    val email = "$name-${Random.nextLong(Long.MAX_VALUE)}@test.local"
    admin.call("POST", "/admin/users", json("email" to email, "password" to "password", "name" to name, "shouldChangePassword" to false))
    return login(email)
  }

  private inner class App(user: Api) : AutoCloseable {
    val rig = Rig(folder.newFolder(), address.toHttpUrl())
    private val capabilities = Capabilities(if (variant == "immich") emptySet() else Capability.entries.toSet(), loaded = true)
    private val registry = ServerLists(rig.scope, rig.sessions, rig.connection.link, rig.cache)
    val sync = AskedSync()
    val collections = Collections(
      rig.scope, rig.sessions, rig.connection, rig.db, LiveCollectionLists(registry, { capabilities }, rig.connection::transport), registry, sync,
      log = { _, text, e -> rig.logged += "$text $e" },
    )
    val timelines = DatabaseTimelines(rig.scope, rig.db, rig.sessions.state, MutableStateFlow(ZoneId.of("UTC")))
    val people get() = collections.people

    init {
      runBlocking { rig.sessions.signIn(AccountKey(id(user.userId), "here"), SessionSecret(address, user.token!!, SignedInUser("", ""))) }
    }

    suspend fun syncs() = assertEquals(SyncResult.Complete(emptySet()), rig.sync())

    suspend fun edit(person: PersonRef, name: String? = null, day: LocalDate? = null) = collections.start(CollectionChange.EditPerson(person, name, day)).await().error

    suspend fun rows(scope: TimelineScope): Int = timelines.open(scope)!!.use { source ->
      (source.state.first { it is TimelineState.Ready } as TimelineState.Ready).snapshot.size
    }

    override fun close() = rig.close()
  }

  private suspend fun <T> Flow<T>.until(what: (T) -> Boolean): T = withTimeout(30_000) { first(what) }

  @Test
  fun `the viewer's own person from the stream to the list and back`() = runBlocking<Unit> {
    val me = newUser("me")
    val photo = me.upload("mine")
    delay(4_000)
    val ann = me.person("Ann", photo)
    App(me).use { app ->
      app.syncs()
      val ref = PersonRef(id(ann))
      assertEquals("Ann", app.people.person(ref).until { it.person != null }.person!!.name)
      assertEquals(1, app.rows(app.people.photos(ref).first().scope!!))
      assertEquals(listOf(ref), app.people.on(id(photo), id(me.userId)).map { it.ref })
      val listed = app.people.list(PeopleQuery()).until { it.origin == PeopleOrigin.Server }
      assertEquals(listOf(ref to "Ann"), listed.people.map { it.ref to it.name })

      assertEquals(null, app.edit(ref, "Anna", LocalDate.of(1990, 1, 2)))
      assertEquals("Anna" to LocalDate.of(1990, 1, 2), app.people.person(ref).first().person!!.run { name to birthDate })
      assertEquals(listOf("Anna"), app.people.list(PeopleQuery()).first().people.map { it.name })
      assertEquals("Anna" to "1990-01-02", me.call("GET", "/people/$ann").run { text("name") to text("birthDate") })
      app.syncs()
      assertEquals("what the stream says is the same", "Anna" to LocalDate.of(1990, 1, 2), app.people.person(ref).first().person!!.run { name to birthDate })
      app.syncs()
      assertEquals("and the one after it settles it", 0L, app.rig.db.read { long("SELECT count(*) FROM patch") })

      me.call("PATCH", "/people/$ann", json("name" to "from the web"))
      app.syncs()
      app.people.person(ref).until { it.person!!.name == "from the web" }

      app.rig.sessions.signOut()
      app.people.list(PeopleQuery()).until { it.people.isEmpty() }
    }
  }

  @Test
  fun `one of a space, for a viewer and then an editor`() = runBlocking<Unit> {
    assumeTrue(variant == "gallery")
    val me = newUser("me")
    val ben = newUser("ben")
    val photo = ben.upload("bens")
    delay(4_000)
    ben.person("Bella", photo)
    val space = ben.call("POST", "/shared-spaces", json("name" to "Family")).text("id")
    ben.call("POST", "/shared-spaces/$space/members", json("userId" to me.userId, "role" to "viewer"))
    ben.call("POST", "/shared-spaces/$space/assets", Json.parseToJsonElement("""{"assetIds":["$photo"]}"""))
    val face = ben.call("GET", "/faces?id=$photo")!!.jsonArray[0].text("id")
    val bella = ben.call("POST", "/shared-spaces/$space/people", json("name" to "Bella", "assetFaceId" to face)).text("id")
    val ref = PersonRef(id(bella), id(space))
    App(me).use { app ->
      app.syncs()
      assertEquals(listOf(ref), app.people.list(PeopleQuery(), id(space)).until { it.origin == PeopleOrigin.Server }.people.map { it.ref })
      val everybody = app.people.list(PeopleQuery()).until { it.origin == PeopleOrigin.Server }
      assertTrue("${everybody.people}", everybody.people.any { it.ref == ref })
      // A link has no space in it.
      assertEquals(ref, app.people.person(PersonRef(id(bella))).until { it.person != null }.person!!.ref)
      assertEquals("Bella", app.people.person(ref).until { it.person != null }.person!!.name)
      val photos = app.people.photos(ref).until { it.scope != null }.scope!!
      assertEquals(TimelineScope.RemoteAssets(listOf(id(photo))), photos)
      assertEquals("a photo of Ben's, through the space", 1, app.rows(photos))
      assertEquals(listOf(ref), app.people.on(id(photo), id(ben.userId)).map { it.ref })

      assertEquals("a viewer", AppError.Forbidden, app.edit(ref, "No"))
      assertEquals("Bella", app.people.person(ref).first().person!!.name)
      ben.call("PATCH", "/shared-spaces/$space/members/${me.userId}", json("role" to "editor"))
      assertEquals(null, app.edit(ref, "Isabella", LocalDate.of(1990, 1, 2)))
      assertEquals("Isabella", app.people.list(PeopleQuery(), id(space)).first().people.single().name)
      val theirs = ben.call("GET", "/shared-spaces/$space/people/$bella")
      assertEquals("Isabella" to "1990-01-02", theirs.text("name") to theirs.text("birthDate"))

      ben.call("DELETE", "/shared-spaces/$space/members/${me.userId}")
      app.people.again()
      app.people.person(ref).until { it.error == AppError.Forbidden && it.person == null }
      app.people.photos(ref).until { it.error == AppError.Forbidden && it.scope == null }
    }
  }

  /**
   * A server with the space people streams (open-noodle/gallery 1379): the list built here from what they bring is the one the
   * server lists, through a nickname, a favorite, a hidden person, and their undoing. Run with `GNA_GALLERY_IMAGE` of such a build.
   */
  @Test
  fun `a space's people are built here from the streams as the server lists them`() = runBlocking<Unit> {
    assumeTrue(variant == "gallery")
    val declared = Api(null).call("GET", "/server/features")!!.jsonObject["syncRequestTypes"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
    assumeTrue("a server without the space people streams", "SharedSpacePeopleV1" in declared)
    val me = newUser("me")
    val ben = newUser("ben")
    val photos = listOf(ben.upload("one"), ben.upload("two"))
    delay(4_000)
    for ((name, photo) in listOf("Bella" to photos[0], "Carl" to photos[0], "" to photos[1])) ben.person(name, photo)
    val space = ben.call("POST", "/shared-spaces", json("name" to "Family")).text("id")
    ben.call("POST", "/shared-spaces/$space/members", json("userId" to me.userId, "role" to "viewer"))
    ben.call("POST", "/shared-spaces/$space/assets", Json.parseToJsonElement("""{"assetIds":["${photos[0]}","${photos[1]}"]}"""))
    val faces = photos.flatMap { photo -> ben.call("GET", "/faces?id=$photo")!!.jsonArray.map { it.text("id") to it.jsonObject["person"]?.let { p -> (p as? kotlinx.serialization.json.JsonObject)?.get("name")?.jsonPrimitive?.content } } }
    fun faceOf(name: String) = faces.first { it.second == name }.first
    val bella = ben.call("POST", "/shared-spaces/$space/people", json("name" to "Bella", "assetFaceId" to faceOf("Bella"))).text("id")
    val carl = ben.call("POST", "/shared-spaces/$space/people", json("name" to "Carl", "assetFaceId" to faceOf("Carl"))).text("id")
    ben.call("POST", "/shared-spaces/$space/people", json("assetFaceId" to faceOf("")))
    me.call("PUT", "/shared-spaces/$space/people/$carl/alias", json("alias" to "Uncle"))
    me.call("PUT", "/shared-spaces/$space/people/$carl/favorite")
    App(me).use { app ->
      val read = de.opennoodle.gallery.core.db.DatabaseCollections(app.rig.db)
      val account = AccountKey(id(me.userId), "here")
      suspend fun matches(what: String) {
        app.syncs()
        assertEquals("the stream brought them in full", 1L, app.rig.db.read { long("SELECT space_people FROM sync_state") })
        app.people.again()
        val server = app.people.list(PeopleQuery(), id(space)).until { it.origin == PeopleOrigin.Server && !it.isRefreshing }.people
        val here = read.spacePeople(account, id(space), app.sync.preferences.value?.minimumFaces ?: UserPreferences().minimumFaces).first()!!
          .sortedWith(comparePeople(PeopleSort.PhotoCount))
        fun Person.seen() = listOf(ref, name, isFavorite, this.photos, isPet)
        assertEquals(what, server.map { it.seen() }, here.map { it.seen() })
      }
      matches("named, nicknamed and a favorite")
      assertEquals(setOf("Bella", "Uncle"), read.spacePeople(account, id(space), 3).first()!!.map { it.name }.toSet())
      assertEquals(listOf(PersonRef(id(carl), id(space))), read.spacePeople(account, id(space), 3).first()!!.filter { it.isFavorite }.map { it.ref })

      ben.call("PUT", "/shared-spaces/$space/people/$bella", json("isHidden" to true))
      me.call("DELETE", "/shared-spaces/$space/people/$carl/alias")
      me.call("DELETE", "/shared-spaces/$space/people/$carl/favorite")
      matches("hidden, and the nickname and favorite taken back")
      assertEquals(listOf("Carl" to false), read.spacePeople(account, id(space), 3).first()!!.map { it.name to it.isFavorite })

      ben.call("DELETE", "/shared-spaces/$space/members/${me.userId}")
      app.syncs()
      assertEquals("a space that is left takes its people", 0L, app.rig.db.read { long("SELECT count(*) FROM shared_space_person") })
    }
  }

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun servers() = listOf(arrayOf<Any>("gallery", 24811), arrayOf<Any>("old", 24812), arrayOf<Any>("immich", 24813))
  }
}
