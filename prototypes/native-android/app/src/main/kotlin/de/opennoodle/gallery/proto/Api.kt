package de.opennoodle.gallery.proto

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

class Api(context: Context, server: String) {
  val base = server.trim().trimEnd('/').let { if (it.startsWith("http")) it else "https://$it" } + "/api"
  var header: Pair<String, String>? = null
  private val http = OkHttpClient.Builder().cache(Cache(File(context.cacheDir, "http"), 512L shl 20)).build()

  private fun request(path: String) = Request.Builder().url(base + path)
    .apply { this@Api.header?.let { header(it.first, it.second) } }

  fun bytes(path: String): ByteArray = http.newCall(request(path).build()).execute().use {
    if (!it.isSuccessful) throw IOException("HTTP ${it.code} for $path")
    it.body.bytes()
  }

  suspend fun json(path: String) = withContext(Dispatchers.IO) { JSONObject(String(bytes(path))) }

  suspend fun demoLogin() = withContext(Dispatchers.IO) {
    http.newCall(request("/auth/demo-login").post(ByteArray(0).toRequestBody()).build()).execute().use {
      if (!it.isSuccessful) throw IOException("Demo login failed: HTTP ${it.code}")
      header = "Authorization" to "Bearer " + JSONObject(it.body.string()).getString("accessToken")
    }
  }

  fun apiKey(key: String) {
    header = "x-api-key" to key.trim()
  }

  suspend fun library(): Library = withContext(Dispatchers.IO) {
    val q = "visibility=timeline&withStacked=true&withSharedSpaces=true"
    val buckets = JSONArray(String(bytes("/timeline/buckets?$q")))
    val gate = Semaphore(8)
    val parts = coroutineScope {
      (0 until buckets.length()).map { i ->
        async {
          gate.withPermit {
            JSONObject(String(bytes("/timeline/bucket?timeBucket=${buckets.getJSONObject(i).getString("timeBucket")}&$q")))
          }
        }
      }.awaitAll()
    }
    val id = ArrayList<String>()
    val day = ArrayList<Int>()
    val minute = ArrayList<Int>()
    val ratio = ArrayList<Float>()
    val video = ArrayList<Boolean>()
    val hash = ArrayList<ByteArray?>()
    val place = ArrayList<String?>()
    for (p in parts) {
      val ids = p.getJSONArray("id")
      val created = p.getJSONArray("fileCreatedAt")
      val offsets = p.getJSONArray("localOffsetHours")
      val ratios = p.getJSONArray("ratio")
      val images = p.getJSONArray("isImage")
      val hashes = p.getJSONArray("thumbhash")
      val cities = p.optJSONArray("city")
      for (j in 0 until ids.length()) {
        id.add(ids.getString(j))
        val t = LocalDateTime.parse(created.getString(j).take(19)).plus((offsets.optDouble(j, 0.0) * 60).toLong(), ChronoUnit.MINUTES)
        day.add(t.toLocalDate().toEpochDay().toInt())
        minute.add(t.hour * 60 + t.minute)
        ratio.add(ratios.optDouble(j, 1.0).toFloat().takeIf { it > 0f && it.isFinite() } ?: 1f)
        video.add(!images.getBoolean(j))
        hash.add(if (hashes.isNull(j)) null else runCatching { Base64.decode(hashes.getString(j), Base64.DEFAULT) }.getOrNull())
        place.add(if (cities == null || cities.isNull(j)) null else cities.getString(j))
      }
    }
    Library(
      id.toTypedArray(), day.toIntArray(), minute.toIntArray(), ratio.toFloatArray(), video.toBooleanArray(),
      hash.toTypedArray(), place.toTypedArray(),
    )
  }
}
