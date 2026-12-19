package de.opennoodle.gallery.core.http

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import java.lang.management.ManagementFactory
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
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
  private val moves = MutableSharedFlow<CountDownLatch>(extraBufferCapacity = 8)

  /** Whoever collects it has made all of one change that there is to make when it takes the next. */
  override val changes: Flow<Unit> = flow {
    moves.collect { taken ->
      emit(Unit)
      taken.countDown()
    }
  }

  val listeners get() = moves.subscriptionCount.value

  override fun isConnected() = place != null
  override fun fingerprint() = place

  @Volatile var onLink: java.net.InetAddress? = null
  override fun isOnLink(address: java.net.InetAddress) = address == onLink

  /** Returns when those who listen have taken it in. */
  fun moveTo(place: String?) {
    this.place = place
    val taken = CountDownLatch(listeners)
    moves.tryEmit(taken)
    assertTrue("told of the move", taken.await(LONG, TimeUnit.MILLISECONDS))
  }
}

/** Longer than anything takes, however busy the machine is: to be at its end is to have failed. In milliseconds. */
internal const val LONG = 120_000L

/** For whatever is not about how long is waited. */
internal val patient = ServerWaits(patience = LONG, probe = LONG, discovery = LONG)

internal fun patientClient(log: FileLog, tls: ClientTls? = null): OkHttpClient = galleryHttpClient(ClientIdentity("1", "m"), log, tls).newBuilder()
  .connectTimeout(Duration.ofMillis(LONG)).readTimeout(Duration.ofMillis(LONG)).writeTimeout(Duration.ofMillis(LONG)).build()

internal fun eventually(what: String, condition: () -> Boolean) {
  val deadline = System.nanoTime() + LONG * 1_000_000
  while (!condition()) {
    if (System.nanoTime() > deadline) fail(what)
    Thread.sleep(10)
  }
}

internal fun CountDownLatch.awaitLong(): Boolean = await(LONG, TimeUnit.MILLISECONDS)

/** What this thread did, whoever else the machine worked for meanwhile. */
internal inline fun cpuMillis(block: () -> Unit): Long {
  val threads = ManagementFactory.getThreadMXBean()
  val before = threads.currentThreadCpuTime
  block()
  return (threads.currentThreadCpuTime - before) / 1_000_000
}

/** As much of a server as signing in needs. [answers] decides by path, the rest is 404 in the server's form. */
internal class FakeServer : Dispatcher() {
  val web = MockWebServer().also { it.dispatcher = this }
  val requests = CopyOnWriteArrayList<RecordedRequest>()
  val answers = ConcurrentHashMap<String, (RecordedRequest) -> MockResponse>()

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

    val silent: MockResponse = MockResponse.Builder().headersDelay(LONG, TimeUnit.MILLISECONDS).build()

    fun trickle(body: String): MockResponse =
      MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).throttleBody(1, 1, TimeUnit.SECONDS).build()
  }
}
