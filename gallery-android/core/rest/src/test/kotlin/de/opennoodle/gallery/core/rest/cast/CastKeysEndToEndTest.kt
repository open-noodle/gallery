package de.opennoodle.gallery.core.rest.cast

import de.opennoodle.gallery.core.http.HttpTransport
import kotlinx.coroutines.delay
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
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.random.Random

/**
 * What a television gets to fetch with, against the servers of `tools/testserver.sh up` when `GNA_TESTSERVERS` is set: the pass
 * opens photos and nothing else, and is gone once taken back. Beside it what the Flutter app hands over, a 15-minute session,
 * which opens everything, the account and the making of sessions included.
 */
@RunWith(Parameterized::class)
class CastKeysEndToEndTest(private val variant: String, port: Int) {
  private val address = "http://127.0.0.1:${port + (System.getenv("GNA_PORT_OFFSET")?.toInt() ?: 0)}/api"
  private val http = OkHttpClient.Builder().followRedirects(true).build()

  @Before
  fun wanted() = assumeTrue(System.getenv("GNA_TESTSERVERS") != null)

  private fun call(method: String, path: String, token: String? = null, body: okhttp3.RequestBody? = null): Pair<Int, String> =
    http.newCall(
      Request.Builder().url("$address$path").method(method, body ?: if (method == "POST" || method == "DELETE") "{}".toRequestBody(JSON) else null)
        .apply { token?.let { header("Authorization", "Bearer $it") } }.build(),
    ).execute().use { it.code to it.body.string() }

  private fun json(method: String, path: String, token: String? = null, body: String? = null): JsonObject {
    val (code, text) = call(method, path, token, body?.toRequestBody(JSON))
    check(code in 200..299) { "$method $path $code $text" }
    return Json.parseToJsonElement(text).jsonObject
  }

  private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content

  @Test
  fun `the pass opens the photo, and nothing else, until it is taken back`(): Unit = runBlocking {
    val token = json("POST", "/auth/login", body = """{"email":"bob@test.local","password":"password"}""").text("accessToken")
    val image = BufferedImage(320, 240, BufferedImage.TYPE_INT_RGB)
    for (x in 0 until 320) for (y in 0 until 240) image.setRGB(x, y, Random.nextInt())
    val bytes = ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()
    val at = "2024-03-01T10:00:00.000Z"
    val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("deviceAssetId", "cast-${Random.nextInt()}").addFormDataPart("deviceId", "e2e")
      .addFormDataPart("fileCreatedAt", at).addFormDataPart("fileModifiedAt", at)
      .addFormDataPart("assetData", "x.jpg", bytes.toRequestBody("image/jpeg".toMediaType())).build()
    val id = Json.parseToJsonElement(call("POST", "/assets", token, form).second).jsonObject.text("id")
    withTimeout(60_000) { while (json("GET", "/assets/$id", token)["thumbhash"].toString() == "null") delay(300) }

    val keys = CastKeys(HttpTransport(OkHttpClient(), { address.toHttpUrl() }, { header("Authorization", "Bearer $token") }))
    val pass = keys.create("Gallery Cast")
    val key = "apiKey=${pass.secret}"
    // What the receiver is sent, as ServerCastMedia makes it: the full size follows a redirect to the original for a JPEG.
    assertEquals("$variant full size", 200, call("GET", "/assets/$id/thumbnail?size=fullsize&$key").first)
    assertEquals("$variant preview", 200, call("GET", "/assets/$id/thumbnail?size=preview&$key").first)
    val (playback, _) = call("GET", "/assets/$id/video/playback?$key")
    assertTrue("$variant: playing is allowed, a photo is just no video ($playback)", playback != 401 && playback != 403)
    // Nothing else.
    for ((method, path) in listOf("GET" to "/users/me", "POST" to "/sessions", "POST" to "/api-keys", "GET" to "/albums", "GET" to "/assets/$id")) {
      val (code, _) = call(method, "$path?$key")
      assertTrue("$variant: $method $path with the pass is $code", code == 401 || code == 403)
    }
    val (removal, _) = call("DELETE", "/assets?$key", body = """{"ids":["$id"]}""".toRequestBody(JSON))
    assertTrue("$variant: no deleting with the pass ($removal)", removal == 401 || removal == 403)

    keys.delete(pass.id)
    assertEquals("$variant: taken back", 401, call("GET", "/assets/$id/thumbnail?size=preview&$key").first)
    // Twice is fine.
    keys.delete(pass.id)

    // What Flutter hands the receiver instead: a session that can see the account and make itself a lasting one.
    val flutter = json("POST", "/sessions", token, """{"duration":900,"deviceType":"Google Cast","deviceOS":"Cast"}""").text("token")
    assertEquals("$variant: Flutter's token opens the account", 200, call("GET", "/users/me?sessionKey=$flutter").first)
    val lasting = call("POST", "/sessions?sessionKey=$flutter", body = """{"deviceType":"x"}""".toRequestBody(JSON))
    assertEquals("$variant: and makes sessions without end ${lasting.second}", 201, lasting.first)
    call("DELETE", "/assets", token, """{"ids":["$id"],"force":true}""".toRequestBody(JSON))
  }

  private companion object {
    val JSON = "application/json".toMediaType()

    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun variants() = listOf("gallery" to 24811, "old" to 24812, "immich" to 24813).map { arrayOf<Any>(it.first, it.second) }
  }
}
