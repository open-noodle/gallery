package de.opennoodle.gallery.core.http

import okhttp3.Request
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/**
 * What https proves with the app's own client. A proxy that reads the connection with a certificate of its own is refused unless
 * the authority that made it is trusted, and a certificate is taken for the host it names only.
 *
 * Android adds the authorities the user installed through `network_security_config.xml`, which no JVM reads: that half is the
 * platform's, and is seen on a device only. Here the trusted authorities are handed in, as Android's trust manager would hand them.
 */
class TlsTrustTest {
  @get:Rule val folder = TemporaryFolder()

  private val log by lazy { FileLog({ folder.root }, Redactor()) }
  private val servers = mutableListOf<FakeServer>()

  @After
  fun close() = servers.forEach { it.web.close() }

  private val none = object : ClientCertificateSource {
    override fun alias(): String? = null
    override fun isFor(host: String, port: Int) = false
    override fun chain(alias: String): Array<X509Certificate>? = null
    override fun key(alias: String): PrivateKey? = null
  }

  private fun serving(certificate: HeldCertificate): FakeServer = FakeServer().also { server ->
    server.web.useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory())
    server.start()
    servers += server
  }

  private fun fetch(tls: ClientTls, server: FakeServer): Result<Int> = runCatching {
    galleryHttpClient(ClientIdentity("1", "m"), log, tls = tls).newCall(Request(server.web.url("/api/server/ping").newBuilder().host("localhost").build()))
      .execute().use { it.code }
  }

  @Test
  fun `a proxy's own certificate is refused, and taken where its authority is trusted, as a user's installed one would be`() {
    val proxy = HeldCertificate.Builder().certificateAuthority(0).commonName("Some proxy").build()
    val server = serving(HeldCertificate.Builder().signedBy(proxy).addSubjectAlternativeName("localhost").build())
    val refused = fetch(ClientTls(none), server).exceptionOrNull()
    assertTrue("$refused", refused is SSLHandshakeException)
    assertEquals("the server saw nothing", 0, server.requests.size)
    val trusting = HandshakeCertificates.Builder().addTrustedCertificate(proxy.certificate).build()
    assertEquals(200, fetch(ClientTls(none, trusting.trustManager), server).getOrThrow())
  }

  @Test
  fun `a trusted certificate of another host is refused`() {
    val root = HeldCertificate.Builder().certificateAuthority(0).build()
    val server = serving(HeldCertificate.Builder().signedBy(root).addSubjectAlternativeName("photos.example.org").build())
    val trusting = HandshakeCertificates.Builder().addTrustedCertificate(root.certificate).build()
    val refused = fetch(ClientTls(none, trusting.trustManager), server).exceptionOrNull()
    assertTrue("$refused", refused is SSLPeerUnverifiedException || (refused is IOException && refused.cause is SSLPeerUnverifiedException))
    assertEquals("the server saw nothing", 0, server.requests.size)
  }
}
