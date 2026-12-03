package de.opennoodle.gallery.core.rest.cleanup

import de.opennoodle.gallery.core.http.ApiRequest
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.connect.ServerFacts
import de.opennoodle.gallery.core.rest.patient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.putJsonArray
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import javax.imageio.ImageIO
import kotlin.random.Random

/**
 * Library Cleanup against the servers of `tools/testserver.sh up`, when `GNA_TESTSERVERS` is set: the current Gallery has it end to end,
 * the older Gallery answers the one probe 404 and is asked nothing more, and stock Immich is asked nothing at all.
 */
@RunWith(Parameterized::class)
class CleanupEndToEndTest(private val variant: String, port: Int) {
  @get:Rule val folder = TemporaryFolder()

  private val address = "http://127.0.0.1:${port + (System.getenv("GNA_PORT_OFFSET")?.toInt() ?: 0)}/api"
  private val http = OkHttpClient()

  @Before
  fun wanted() = assumeTrue(System.getenv("GNA_TESTSERVERS") != null)

  private fun call(method: String, path: String, token: String? = null, body: okhttp3.RequestBody? = null): JsonObject =
    http.newCall(Request.Builder().url("$address$path").method(method, body).apply { token?.let { header("Authorization", "Bearer $it") } }.build()).execute().use {
      val text = it.body.string()
      check(it.isSuccessful) { "$method $path ${it.code} $text" }
      Json.parseToJsonElement(text).jsonObject
    }

  /** Counts what reaches the server. */
  private class Counting(private val inner: CleanupServer) : CleanupServer by inner {
    var calendars = 0
    override suspend fun calendar(): CleanupCalendar {
      calendars++
      return inner.calendar()
    }
  }

  @Test
  fun `a day's rewind, trashed, finished and undone, where the server has cleanup, and nothing asked where it has not`() = runBlocking {
    val scope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[Job]))
    try {
      val login = call("POST", "/auth/login", body = """{"email":"bob@test.local","password":"password"}""".toRequestBody("application/json".toMediaType()))
      val token = login.getValue("accessToken").jsonPrimitive.content
      val me = RemoteId.parse(login.getValue("userId").jsonPrimitive.content)!!
      val transport = HttpTransport(OkHttpClient().patient(), { address.toHttpUrl() }, { header("Authorization", "Bearer $token") })
      val facts = ServerFacts.load(transport)
      val kind = ServerKind.of(facts.version?.let { Triple(it.major, it.minor, it.patch) }, facts.features?.syncRequestTypes)
      val server = Counting(LiveCleanupServer({ transport }) { "Europe/Lisbon" })
      val actions = object : CleanupActions {
        override suspend fun restore(ids: List<RemoteId>): AppError? = try {
          transport.execute(ApiRequest("POST", listOf("trash", "restore", "assets"), body = buildJsonObject { putJsonArray("ids") { ids.forEach { add(JsonPrimitive("$it")) } } }.toString()))
          null
        } catch (e: AppException) {
          e.error
        }

        override suspend fun stack(ids: List<RemoteId>): AppError? = null
      }
      val hub = CleanupHub(scope, server, MarksStore({ folder.root }), me, { kind }, { facts.features?.trash == true })
      val support = hub.probe().await()
      when (variant) {
        "immich" -> {
          assertEquals(ServerKind.Stock, kind)
          assertEquals(Support.Unsupported, support)
          assertEquals("stock Immich is asked nothing", 0, server.calendars)
          return@runBlocking
        }
        "old" -> {
          assertEquals("a Gallery from before cleanup: 404", Support.Unsupported, support)
          hub.probe().await()
          assertEquals("and not asked again", 1, server.calendars)
          return@runBlocking
        }
      }
      assertTrue("$variant $support", support is Support.Supported)

      // Three photos of one date in two years, of this run only.
      val day = Random.nextInt(1, 29)
      val monthDay = 100 + day
      val ids = listOf(2019, 2019, 2021).mapIndexed { i, year ->
        val image = BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB).apply { for (x in 0 until 64) for (y in 0 until 48) setRGB(x, y, Random.nextInt()) }
        val bytes = ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()
        val at = "$year-01-${"%02d".format(day)}T1$i:00:00.000Z"
        val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("deviceAssetId", "cleanup-$day-$i-${Random.nextInt()}").addFormDataPart("deviceId", "e2e")
          .addFormDataPart("fileCreatedAt", at).addFormDataPart("fileModifiedAt", at).addFormDataPart("assetData", "c$i.jpg", bytes.toRequestBody("image/jpeg".toMediaType())).build()
        RemoteId.parse(call("POST", "/assets", token, form).getValue("id").jsonPrimitive.content)!!
      }

      val session = hub.session(SessionKey(CleanupQueue.Rewind, monthDay), actions, null, {})
      session.settled()
      val mine = session.state.value.photos.filter { it.id in ids }
      assertEquals("$variant ${session.state.value.load}", ids.toSet(), mine.map { it.id }.toSet())
      assertEquals(2021, session.state.value.years.first().year)

      session.trash(ids[0])
      session.favorite(ids[1])
      val result = session.finishDay(keepTheRest = true) { true }
      assertTrue("$variant ${result.error}", result.isApplied)
      assertTrue(result.dayCompleted)
      assertEquals(listOf(ids[0]), result.trashed)
      assertTrue(call("GET", "/assets/${ids[0]}", token).getValue("isTrashed").jsonPrimitive.content.toBoolean())
      assertTrue((hub.support.value as Support.Supported).calendar!!.day(monthDay)!!.reviewed)

      assertEquals(listOf(ids[0]), session.restoreTrashed(result))
      assertFalse(call("GET", "/assets/${ids[0]}", token).getValue("isTrashed").jsonPrimitive.content.toBoolean())

      // Reopened, what was decided is done: the restored photo comes back, the kept ones do not.
      val again = hub.session(SessionKey(CleanupQueue.Rewind, monthDay), actions, null, {})
      again.settled()
      assertEquals(listOf(ids[0]), again.state.value.photos.filter { it.id in ids }.map { it.id })
    } finally {
      scope.cancel()
    }
  }

  private companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun variants() = listOf("gallery" to 24811, "old" to 24812, "immich" to 24813).map { arrayOf<Any>(it.first, it.second) }
  }
}
