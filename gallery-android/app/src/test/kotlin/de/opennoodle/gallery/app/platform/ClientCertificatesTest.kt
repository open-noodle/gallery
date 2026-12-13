package de.opennoodle.gallery.app.platform

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.ClientCertificate
import de.opennoodle.gallery.core.http.NetworkSettings
import de.opennoodle.gallery.core.http.SealedFile
import de.opennoodle.gallery.core.http.SecretCipher
import de.opennoodle.gallery.core.http.StoredNetwork
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.security.PrivateKey
import java.security.cert.X509Certificate

/** Which certificate the handshake is handed: the one installed in Android that the user chose, or the one imported, never the other. */
@RunWith(AndroidJUnit4::class)
class ClientCertificatesTest {
  @get:Rule val folder = TemporaryFolder()

  private val asked = mutableListOf<String>()

  private inner class Keys(private val where: String) : CertificateKeys {
    override fun chain(alias: String): Array<X509Certificate>? {
      asked += "$where chain $alias"
      return null
    }

    override fun key(alias: String): PrivateKey? {
      asked += "$where key $alias"
      return null
    }
  }

  private object Plain : SecretCipher {
    override fun seal(plain: ByteArray) = plain
    override fun open(sealed: ByteArray) = sealed
  }

  private fun certificates(chosen: ClientCertificate?): ClientCertificates {
    val settings = NetworkSettings(SealedFile(File(folder.root, "network"), Plain, StoredNetwork.serializer()) { throw it })
    runBlocking { settings.update { it.copy(certificate = chosen) } }
    return ClientCertificates(ApplicationProvider.getApplicationContext(), settings, {}, installed = Keys("installed"), imported = Keys("imported"))
  }

  @Test
  fun `an installed one is asked of Android by the alias the user chose`() {
    val source = certificates(ClientCertificate("home-nas", installed = true, origin = "https://nas.lan")).source
    assertEquals("home-nas", source.alias())
    source.chain("home-nas")
    source.key("home-nas")
    assertEquals(listOf("installed chain home-nas", "installed key home-nas"), asked)
  }

  @Test
  fun `an imported one is read from the app's own store, under its one name, whatever it was called`() {
    val source = certificates(ClientCertificate("CN=alice", installed = false, origin = "https://nas.lan")).source
    val alias = source.alias()
    assertEquals("client_certificate", alias)
    source.chain(alias!!)
    source.key(alias)
    assertEquals(listOf("imported chain client_certificate", "imported key client_certificate"), asked)
  }

  @Test
  fun `without a choice there is none, and only the server it was chosen for is shown it`() {
    assertNull(certificates(null).source.alias())
    val source = certificates(ClientCertificate("home-nas", installed = true, origin = "https://nas.lan:8443")).source
    assertTrue(source.isFor("nas.lan", 8443))
    assertFalse(source.isFor("nas.lan", 443))
    assertFalse(source.isFor("evil.test", 8443))
    assertTrue(asked.isEmpty())
  }
}
