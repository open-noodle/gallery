package de.opennoodle.gallery.app

import android.Manifest
import android.net.ConnectivityManager
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.core.api.AddressCheck
import de.opennoodle.gallery.core.api.AddressSettings
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Automatic URL switching with the real Wi-Fi of an emulator, whose name Android tells, and which is turned off and on: never on
 * somebody's phone. The server at home is this device by its address in the network, so a plain http one that has to be verified there.
 */
class AddressesOnDeviceTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val account = AccountKey(RemoteId(0, 1), "addresses")

  private inner class Server : Dispatcher() {
    val web = MockWebServer().also { it.dispatcher = this }

    override fun dispatch(request: RecordedRequest): MockResponse {
      fun json(body: String, code: Int = 200) = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json; charset=utf-8").body(body).build()
      return when (request.url.encodedPath) {
        "/api/server/ping" -> json("""{"res":"pong"}""")
        "/api/users/me" -> if ("a-token" in request.headers["Cookie"].orEmpty()) json("""{"id":"${account.userId}"}""") else json("{}", 401)
        else -> json("""{"message":"Cannot"}""", 404)
      }
    }
  }

  private fun shell(command: String) =
    ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes().decodeToString() }

  private fun ownAddress(): InetAddress? {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    return manager.getLinkProperties(manager.activeNetwork)?.linkAddresses?.map { it.address }?.firstOrNull { it is Inet4Address }
  }

  @Test
  fun the_session_follows_the_wifi() = runBlocking {
    assumeTrue(Build.HARDWARE in listOf("ranchu", "goldfish"))
    val away = Server()
    val home = Server()
    away.web.start(InetAddress.getByName("127.0.0.1"), 0)
    home.web.start(InetAddress.getByName("0.0.0.0"), 0)
    val core = (context.applicationContext as GalleryApp).graph.core.await()
    core.signIn.signOut()
    try {
      for (permission in listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION)) {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
      }
      shell("cmd location set-location-enabled true")
      shell("svc wifi enable")
      val name = withTimeoutOrNull(60_000) {
        var read = core.wifi.read()
        while (read == null) {
          delay(500)
          read = core.wifi.read()
        }
        read
      }
      // Emulators that share one network daemon may get no address there: start one with -feature -WiFiPacketStream.
      assumeNotNull(name)
      val own = withTimeout(60_000) {
        while (ownAddress() == null) delay(200)
        ownAddress()!!
      }
      val endpoint = "http://127.0.0.1:${away.web.port}/api"
      val origin = "http://127.0.0.1:${away.web.port}"
      core.sessions.signIn(account, SessionSecret(endpoint, "a-token", SignedInUser("", ""), setOf(origin), setOf(origin)))
      core.addresses.disclose()
      core.addresses.setWifi(name!!)
      val local = "http://${own.hostAddress}:${home.web.port}"
      val id = core.addresses.setLocal(local)!!
      core.addresses.setEnabled(true)
      delay(1_000)
      assertEquals("nothing goes to what was only typed", 0, home.web.requestCount)
      core.addresses.check(id)
      val question = core.addresses.checks.value[id] as AddressCheck.PlainHttp
      core.addresses.check(id, question)
      assertEquals(AddressCheck.Works, core.addresses.checks.value[id])
      core.until("$local/api")
      withTimeout(30_000) { core.connection.link.first { it?.address == local } }

      shell("svc wifi disable")
      core.until(endpoint)
      shell("svc wifi enable")
      core.until("$local/api")

      assertNotNull(core.addresses.settings.value.local)
      core.signIn.signOut()
      withTimeout(30_000) { core.addresses.settings.first { it == AddressSettings() } }
      assertFalse(core.addresses.settings.value.disclosed)
    } finally {
      shell("svc wifi enable")
      core.signIn.signOut()
      away.web.close()
      home.web.close()
    }
  }

  private suspend fun AppCore.until(endpoint: String) = withTimeout(90_000) { while (sessions.secret?.endpoint != endpoint) delay(200) }
}
