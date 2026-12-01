package de.opennoodle.gallery.core.http

import kotlinx.coroutines.flow.MutableSharedFlow
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Real encryption with a key in memory; [lost] is what a Keystore does after its key is gone. */
internal class MemoryCipher(var lost: Boolean = false) : SecretCipher {
  private val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")

  override fun seal(plain: ByteArray): ByteArray {
    check(!lost) { "no key" }
    val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
    return cipher.iv + cipher.doFinal(plain)
  }

  override fun open(sealed: ByteArray): ByteArray {
    check(!lost) { "no key" }
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, 12))
    return cipher.doFinal(sealed, 12, sealed.size - 12)
  }
}

internal class FakeNetwork(@Volatile var place: String? = "home") : NetworkState {
  override val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
  override fun isConnected() = place != null
  override fun fingerprint() = place

  fun moveTo(place: String?) {
    this.place = place
    changes.tryEmit(Unit)
  }
}

/** As much of a server as signing in needs. [answers] decides by path, the rest is 404 in the server's form. */
internal class FakeServer : Dispatcher() {
  val web = MockWebServer().also { it.dispatcher = this }
  val requests = CopyOnWriteArrayList<RecordedRequest>()
  val answers = mutableMapOf<String, (RecordedRequest) -> MockResponse>()

  init {
    answers["/api/server/ping"] = { json("""{"res":"pong"}""") }
  }

  fun start() = apply { web.start() }

  val paths get() = requests.map { it.url.encodedPath }

  override fun dispatch(request: RecordedRequest): MockResponse {
    requests += request
    return answers[request.url.encodedPath]?.invoke(request) ?: json("""{"message":"Cannot ${request.method} ${request.url.encodedPath}"}""", 404)
  }

  companion object {
    fun json(body: String, code: Int = 200): MockResponse =
      MockResponse.Builder().code(code).addHeader("Content-Type", "application/json; charset=utf-8").body(body).build()

    /** A 401 of the server itself, which numbers its answers. */
    fun refusal(message: String = "Invalid user token"): MockResponse =
      json("""{"message":"$message"}""", 401).newBuilder().addHeader("X-Correlation-ID", "pi67saon").build()

    fun page(code: Int = 200): MockResponse =
      MockResponse.Builder().code(code).addHeader("Content-Type", "text/html").body("<html><form>Sign in to this Wi-Fi</form></html>").build()

    fun redirect(to: String, code: Int = 308): MockResponse = MockResponse.Builder().code(code).addHeader("Location", to).build()

    val silent: MockResponse = MockResponse.Builder().headersDelay(60, TimeUnit.SECONDS).build()

    fun trickle(body: String): MockResponse =
      MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).throttleBody(1, 1, TimeUnit.SECONDS).build()
  }
}
