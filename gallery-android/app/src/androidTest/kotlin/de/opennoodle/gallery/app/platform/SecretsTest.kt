package de.opennoodle.gallery.app.platform

import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.api.SessionEndHook
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.http.ClientIdentity
import de.opennoodle.gallery.core.http.ClientTls
import de.opennoodle.gallery.core.http.FileLog
import de.opennoodle.gallery.core.http.FileSessionStore
import de.opennoodle.gallery.core.http.NetworkSettings
import de.opennoodle.gallery.core.http.Redactor
import de.opennoodle.gallery.core.http.SealedFile
import de.opennoodle.gallery.core.http.SessionManager
import de.opennoodle.gallery.core.http.StoredNetwork
import de.opennoodle.gallery.core.http.galleryHttpClient
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.crypto.AEADBadTagException

/** What only a device's Keystore can show (spec 4.6). */
class SecretsTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val folder = File(context.cacheDir, "secrets-test")
  private val alias = "test.secrets"
  private val log = FileLog({ folder }, Redactor())

  private fun keystore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

  @Before
  @After
  fun clean() {
    folder.deleteRecursively()
    keystore().run { listOf(alias, "client_certificate").filter(::containsAlias).forEach(::deleteEntry) }
  }

  @Test
  fun secretsAreSealedWithAKeyThatNeedsNoUser() {
    val cipher = KeystoreCipher(alias)
    val plain = "t0ken".toByteArray()
    val sealed = cipher.seal(plain)
    assertFalse("t0ken" in String(sealed, Charsets.ISO_8859_1))
    assertArrayEquals(plain, KeystoreCipher(alias).open(sealed))
    assertFalse("each time differently", sealed.contentEquals(cipher.seal(plain)))
    sealed[sealed.size - 1] = (sealed.last() + 1).toByte()
    assertThrows(AEADBadTagException::class.java) { cipher.open(sealed) }
  }

  @Test
  fun aLostKeyEndsTheSessionInOrderAndTheNextSignInWorks() = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val store = FileSessionStore(File(folder, "session"), KeystoreCipher(alias), log)
    val ended = mutableListOf<SessionEnd>()
    suspend fun start() = SessionManager.restore(scope, store, listOf(SessionEndHook { _, why -> ended += why })) { throw it }
    val account = store.accountOf(RemoteId(1, 2), "https://photos.test/api")
    val secret = SessionSecret("https://photos.test/api", "t0ken", SignedInUser("Alice", "a@test"))
    val session = start().signIn(account, secret)
    assertEquals(SessionState.Active(session), start().state.value)
    keystore().deleteEntry(alias)
    val after = start()
    assertEquals(SessionState.Expired(account), after.state.value)
    assertEquals(listOf(SessionEnd.Expired), ended)
    assertNull(after.secret)
    after.signIn(account, secret)
    assertEquals(secret, start().secret)
  }

  @Test
  fun anImportedCertificateIsShownToTheServerThatWantsOne() = runBlocking {
    for (kind in listOf("RSA", "EC")) {
      val root = HeldCertificate.Builder().certificateAuthority(0).build()
      fun signed() = HeldCertificate.Builder().signedBy(root).apply { if (kind == "RSA") rsa2048() else ecdsa256() }
      val ofServer = signed().addSubjectAlternativeName("localhost").build()
      val ofUser = signed().commonName("alice").build()
      val serverSide = HandshakeCertificates.Builder().heldCertificate(ofServer).addTrustedCertificate(root.certificate).build()
      val clientSide = HandshakeCertificates.Builder().addTrustedCertificate(root.certificate).build()
      val server = MockWebServer()
      server.useHttps(serverSide.sslSocketFactory())
      server.requireClientAuth()
      repeat(3) { server.enqueue(MockResponse.Builder().body("in").build()) }
      server.start()

      val settings = NetworkSettings(SealedFile(File(folder, "settings"), KeystoreCipher(alias), StoredNetwork.serializer()) { throw it })
      lateinit var reconnect: () -> Unit
      val certificates = ClientCertificates(context, settings, { reconnect() })
      val tls = ClientTls(certificates.source, clientSide.trustManager)
      val client = galleryHttpClient(ClientIdentity("1", "m"), log, tls = tls)
      reconnect = {
        tls.reload()
        client.connectionPool.evictAll()
      }

      assertThrows(IOException::class.java) { client.get(server) }
      assertFalse("a wrong password", certificates.import("https://localhost:${server.port}", pkcs12(ofUser, "right"), "wrong"))
      assertFalse("not a certificate", certificates.import("https://localhost:${server.port}", "hello".toByteArray(), ""))
      assertNull(settings.state.value.certificate)
      assertTrue(certificates.import("https://elsewhere.test:443", pkcs12(ofUser, "right"), "right"))
      assertThrows("it is another server's", IOException::class.java) { client.get(server) }
      assertTrue(certificates.import("https://localhost:${server.port}", pkcs12(ofUser, "right"), "right"))
      assertEquals("CN=alice", settings.state.value.certificate?.name)
      assertEquals("$kind in", "$kind " + client.get(server))
      assertEquals("CN=alice", (server.takeRequest().handshake!!.peerCertificates.first() as X509Certificate).subjectX500Principal.name)
      certificates.remove()
      assertThrows(IOException::class.java) { client.get(server) }
      assertFalse(keystore().containsAlias("client_certificate"))
      server.close()
    }
  }

  private fun OkHttpClient.get(server: MockWebServer) =
    newCall(Request.Builder().url(server.url("/").newBuilder().host("localhost").build()).build()).execute().use { it.body.string() }

  private fun pkcs12(held: HeldCertificate, password: String): ByteArray = ByteArrayOutputStream().also { out ->
    KeyStore.getInstance("PKCS12").apply {
      load(null, null)
      setKeyEntry("mine", held.keyPair.private, password.toCharArray(), arrayOf(held.certificate))
      store(out, password.toCharArray())
    }
  }.toByteArray()
}
