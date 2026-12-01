package de.opennoodle.gallery.core.rest.transfer

import de.opennoodle.gallery.core.rest.links.LiveSharedLinks
import de.opennoodle.gallery.core.rest.links.LinkOptions
import de.opennoodle.gallery.core.rest.links.LinkDraft
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.api.ServerLists
import de.opennoodle.gallery.core.api.ServerCache
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SessionStore
import de.opennoodle.gallery.core.api.ShareQuality
import de.opennoodle.gallery.core.api.SharedFile
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.api.StoredSession
import de.opennoodle.gallery.core.api.TaskProgressStore
import de.opennoodle.gallery.core.http.ClientIdentity
import de.opennoodle.gallery.core.http.FileLog
import de.opennoodle.gallery.core.http.NetworkState
import de.opennoodle.gallery.core.http.Redactor
import de.opennoodle.gallery.core.http.ServerConnection
import de.opennoodle.gallery.core.http.SessionManager
import de.opennoodle.gallery.core.http.galleryHttpClient
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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
import java.security.MessageDigest
import java.util.Base64
import javax.imageio.ImageIO
import kotlin.random.Random

/** Downloads, shares and links against the servers of `tools/testserver.sh up`, when `GNA_TESTSERVERS` is set. */
@RunWith(Parameterized::class)
class TransferEndToEndTest(private val variant: String, port: Int) {
  @get:Rule val folder = TemporaryFolder()

  private val address = "http://127.0.0.1:${port + (System.getenv("GNA_PORT_OFFSET")?.toInt() ?: 0)}/api"
  private val http = OkHttpClient()

  @Before
  fun wanted() = assumeTrue(System.getenv("GNA_TESTSERVERS") != null)

  private fun answer(method: String, path: String, token: String? = null, body: okhttp3.RequestBody? = null): JsonObject =
    http.newCall(Request.Builder().url("$address$path").method(method, body).apply { token?.let { header("Authorization", "Bearer $it") } }.build()).execute().use {
      val text = it.body.string()
      check(it.isSuccessful) { "$method $path ${it.code} $text" }
      Json.parseToJsonElement(text).jsonObject
    }

  private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content

  @Test
  fun `a photo onto the phone, to another app, and as a link`() = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      val login = answer("POST", "/auth/login", body = """{"email":"bob@test.local","password":"password"}""".toRequestBody("application/json".toMediaType()))
      val token = login.text("accessToken")
      val image = BufferedImage(640, 480, BufferedImage.TYPE_INT_RGB)
      for (x in 0 until 640) for (y in 0 until 480) image.setRGB(x, y, Random.nextInt())
      val bytes = ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()
      val at = "2024-03-01T10:00:00.000Z"
      val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("deviceAssetId", "x").addFormDataPart("deviceId", "e2e")
        .addFormDataPart("fileCreatedAt", at).addFormDataPart("fileModifiedAt", at)
        .addFormDataPart("assetData", "x.jpg", bytes.toRequestBody("image/jpeg".toMediaType())).build()
      val id = answer("POST", "/assets", token, form).text("id")
      withTimeout(60_000) { while (answer("GET", "/assets/$id", token)["thumbhash"].toString() == "null") delay(300) }

      val log = FileLog({ folder.root.resolve("log") }, Redactor())
      val store = object : SessionStore {
        override suspend fun load() = StoredSession()
        override suspend fun save(stored: StoredSession) = Unit
        override suspend fun destroySecret(reason: SessionEnd) = Unit
      }
      val network = object : NetworkState {
        override val changes = MutableSharedFlow<Unit>()
        override fun isConnected() = true
        override fun fingerprint() = "home"
      }
      val sessions = SessionManager.restore(scope, store, emptyList()) { throw it }
      val connection = ServerConnection(scope, sessions, galleryHttpClient(ClientIdentity("5.12.0", "m"), log), { emptyList() }, network, MutableStateFlow(false), log)
      val session = sessions.signIn(AccountKey(RemoteId.parse(login.text("userId"))!!, "here"), SessionSecret("${address.toHttpUrl()}", token, SignedInUser("", "")))
      val photo = AssetDetails(
        AssetRef(RowKey(0, 1), RemoteId.parse(id)), RemoteId.parse(login.text("userId")), AssetKind.Image, "x.jpg", 0, 0, 1, 1, null, false, false, null, false,
        false, AssetVisibility.Timeline, null, null, null, null, null, null, 0,
      )
      val tasks = TaskProgressStore()
      val phone = Phone()

      val downloaded = Downloads(scope, sessions, connection, phone, phone, tasks).start(listOf(photo)).await()
      assertEquals("$variant ${downloaded.failed}", 1, downloaded.done.size)
      assertTrue(phone.files.values.single().second.contentEquals(bytes))
      assertEquals(
        "$variant: what is stored with it is what the server matches it by", answer("GET", "/assets/$id", token).text("checksum"),
        Base64.getEncoder().encodeToString(phone.checksums.values.single()),
      )
      assertEquals(MessageDigest.getInstance("SHA-1").digest(bytes).toList(), phone.checksums.values.single().toList())

      val shares = OutgoingShares(scope, sessions, connection, folder.root.resolve("outgoing"), tasks)
      val original = shares.prepare(listOf(photo), ShareQuality.Original).await().files.single() as SharedFile.Copy
      assertEquals("image/jpeg" to "x.jpg", original.type to original.name)
      assertTrue(original.file.readBytes().contentEquals(bytes))
      val preview = shares.prepare(listOf(photo), ShareQuality.Preview).await().files.single() as SharedFile.Copy
      assertTrue("$variant ${preview.name} ${preview.type}", preview.name.startsWith("x-preview.") && preview.type!!.startsWith("image/") && preview.file.length() > 1_000)

      val lists = ServerLists(scope, sessions, connection.link, NoCache)
      val links = LiveSharedLinks(scope, sessions, lists, { Capabilities.Unknown }, transport = connection::transport)
      val link = links.create(LinkDraft(listOf(RemoteId.parse(id)!!), options = LinkOptions(description = "from a test"))).await().link!!
      val shown = answer("GET", "/shared-links/me?key=${link.key}")
      assertEquals(listOf(id), shown.getValue("assets").jsonArray.map { it.jsonObject.text("id") })
    } finally {
      scope.cancel()
    }
  }

  private object NoCache : ServerCache {
    override suspend fun read(account: AccountKey, key: String): String? = null
    override suspend fun write(account: AccountKey, key: String, value: String) = Unit
    override suspend fun clear(account: AccountKey) = Unit
  }

  private companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun variants() = listOf("gallery" to 24811, "old" to 24812, "immich" to 24813).map { arrayOf<Any>(it.first, it.second) }
  }
}
