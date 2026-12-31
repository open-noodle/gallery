package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.core.http.ClientIdentity
import de.opennoodle.gallery.core.http.FileLog
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.http.Redactor
import de.opennoodle.gallery.core.http.galleryHttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
import java.time.ZoneOffset
import java.util.UUID
import javax.imageio.ImageIO
import kotlin.random.Random

/**
 * Search against the servers of `tools/testserver.sh up`, when `GNA_TESTSERVERS` is set: the current Gallery answers options with
 * counts, the older one its suggestion lists, stock Immich neither, and each finds the favorite of three new photos.
 */
@RunWith(Parameterized::class)
class SearchEndToEndTest(private val variant: String, port: Int) {
  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun servers() = listOf(arrayOf<Any>("gallery", 24811), arrayOf<Any>("old", 24812), arrayOf<Any>("immich", 24813))
  }

  @get:Rule val folder = TemporaryFolder()

  private val address = "http://127.0.0.1:${port + (System.getenv("GNA_PORT_OFFSET")?.toInt() ?: 0)}/api"
  private val http = OkHttpClient()

  @Before
  fun wanted() = assumeTrue(System.getenv("GNA_TESTSERVERS") != null)

  private fun answer(method: String, path: String, token: String? = null, body: okhttp3.RequestBody? = null): JsonObject =
    http.newCall(Request.Builder().url("$address$path").method(method, body).apply { token?.let { header("Authorization", "Bearer $it") } }.build()).execute().use {
      val text = it.body.string()
      check(it.isSuccessful) { "$method $path ${it.code} $text" }
      if (text.isBlank()) JsonObject(emptyMap()) else Json.parseToJsonElement(text).jsonObject
    }

  private fun upload(token: String, at: String): String {
    val image = BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB)
    for (x in 0 until 64) for (y in 0 until 48) image.setRGB(x, y, Random.nextInt())
    val bytes = ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()
    val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("deviceAssetId", UUID.randomUUID().toString()).addFormDataPart("deviceId", "e2e-search")
      .addFormDataPart("fileCreatedAt", at).addFormDataPart("fileModifiedAt", at)
      .addFormDataPart("assetData", "search-${UUID.randomUUID()}.jpg", bytes.toRequestBody("image/jpeg".toMediaType())).build()
    return answer("POST", "/assets", token, form).getValue("id").jsonPrimitive.content
  }

  @Test
  fun `options as the server can give them, and the favorite among new photos`() = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      val token = answer("POST", "/auth/login", body = """{"email":"bob@test.local","password":"password"}""".toRequestBody("application/json".toMediaType()))
        .getValue("accessToken").jsonPrimitive.content
      // A year of its own, so whatever earlier runs left does not count.
      val year = 1990 + Random.nextInt(0, 30)
      val ids = (1..3).map { upload(token, "$year-0$it-01T10:00:00.000Z") }
      answer("PATCH", "/assets", token, """{"ids":["${ids[1]}"],"isFavorite":true}""".toRequestBody("application/json".toMediaType()))
      // The app's own client: it says it is Gallery's, as the app does.
      val client = galleryHttpClient(ClientIdentity("5.12.0", "e2e"), FileLog({ folder.root.resolve("log") }, Redactor())).newBuilder()
        .addInterceptor { it.proceed(it.request().newBuilder().header("Authorization", "Bearer $token").build()) }.build()
      val server = LiveSearchServer(HttpTransport(client, { address.toHttpUrl() }))
      val core = SearchCore(SearchScope.Photos(), server, scope, SearchState().date(DateFilter.Year(year)), { LocalDate.of(2026, 12, 3) }, ZoneOffset.UTC, SearchTiming(0, 0))

      val capabilities = withTimeout(20_000) { core.capabilities.first { it != null } }!!
      when (variant) {
        "gallery" -> assertTrue("$capabilities", capabilities.isGallery && capabilities.searchOptions)
        "old" -> assertTrue("$capabilities", capabilities.isGallery && !capabilities.searchOptions)
        else -> assertFalse("$capabilities", capabilities.isGallery)
      }
      // The server indexes new photos for a moment; asked again until they are there.
      val all = withTimeout(60_000) {
        var results: Results
        while (true) {
          results = core.results.first { !it.loading && (it.forState == core.state.value || it.error != null) }
          assertNull("${(results.error as? de.opennoodle.gallery.core.model.AppException)?.error}", results.error)
          if ((results.total ?: results.hits?.size) == 3) break
          delay(1_000)
          core.update { it.order(SearchOrder.Oldest) }
          core.update { it.order(SearchOrder.Newest) }
        }
        results
      }
      assertEquals(3, all.total ?: all.hits?.size)

      // An answer from the server's cache is asked again until it is fresh.
      val options = withTimeout(60_000) {
        core.options.first { it.forState == core.state.value && it.isSettled && !it.stale && (variant != "gallery" || it.months.orEmpty().any { m -> m.year == year }) }
      }
      assertNull("${options.error}", options.error)
      when (variant) {
        "gallery" -> {
          assertTrue(options.hasCounts)
          assertEquals(3, options.total)
          // The months leave their own filter out, so the histogram shows every year.
          assertTrue("${options.months}", options.months!!.containsAll(listOf(MonthCount(year, 3, 1), MonthCount(year, 2, 1), MonthCount(year, 1, 1))))
          assertTrue(options.availability!!.hasFavorites)
        }
        "old" -> {
          assertFalse(options.hasCounts)
          assertEquals(3, options.months!!.sumOf { it.count })
        }
        else -> assertFalse(options.facetsSupported)
      }

      core.update { it.favoritesOnly(true) }
      val favorite = withTimeout(30_000) { core.results.first { !it.loading && (it.forState == core.state.value || it.error != null) } }
      assertNull("${(favorite.error as? de.opennoodle.gallery.core.model.AppException)?.error}", favorite.error)
      val found = if (favorite.source == ResultsSource.Timeline) favorite.buckets!!.flatMap { core.bucket(it.month, favorite) } else favorite.hits!!
      assertEquals(listOf(ids[1]), found.map { it.id })
      assertTrue(found.single().isFavorite)
      core.close()
    } finally {
      scope.cancel()
    }
  }
}
