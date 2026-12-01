package de.opennoodle.gallery.app.platform

import android.content.Context
import android.security.KeyChain
import de.opennoodle.gallery.core.api.ClientCertificate
import de.opennoodle.gallery.core.http.ClientCertificateSource
import de.opennoodle.gallery.core.http.NetworkSettings
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate

/** The client certificate of one server: one installed in Android, or one imported into this app's own Keystore. */
class ClientCertificates(
  private val context: Context,
  private val settings: NetworkSettings,
  /** Runs after every change. */
  private val onChange: () -> Unit,
  private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
  val source = object : ClientCertificateSource {
    override fun alias(): String? = settings.state.value.certificate?.let { if (it.installed) it.name else IMPORTED }

    override fun isFor(host: String, port: Int) = settings.state.value.certificateIsFor(host, port)

    override fun chain(alias: String): Array<X509Certificate>? =
      if (isInstalled()) KeyChain.getCertificateChain(context, alias) else store().getCertificateChain(alias)?.map { it as X509Certificate }?.toTypedArray()

    override fun key(alias: String): PrivateKey? =
      if (isInstalled()) KeyChain.getPrivateKey(context, alias) else store().getKey(alias, null) as? PrivateKey

    private fun isInstalled() = settings.state.value.certificate?.installed == true
  }

  /** False when the file or its password is wrong. */
  suspend fun import(origin: String, pkcs12: ByteArray, password: String): Boolean = withContext(dispatcher) {
    val name = try {
      val file = KeyStore.getInstance("PKCS12").apply { load(pkcs12.inputStream(), password.toCharArray()) }
      val alias = file.aliases().asSequence().first { file.isKeyEntry(it) }
      val chain = file.getCertificateChain(alias)
      val store = store()
      if (store.containsAlias(IMPORTED)) store.deleteEntry(IMPORTED)
      store.setKeyEntry(IMPORTED, file.getKey(alias, password.toCharArray()), null, chain)
      (chain.first() as X509Certificate).subjectX500Principal.name
    } catch (_: Exception) {
      return@withContext false
    }
    choose(ClientCertificate(name, installed = false, origin))
    true
  }

  suspend fun useInstalled(origin: String, alias: String) = choose(ClientCertificate(alias, installed = true, origin))

  suspend fun remove() {
    choose(null)
    withContext(dispatcher) { store().run { if (containsAlias(IMPORTED)) deleteEntry(IMPORTED) } }
  }

  private suspend fun choose(certificate: ClientCertificate?) {
    settings.update { it.copy(certificate = certificate) }
    onChange()
  }

  private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

  private companion object {
    const val IMPORTED = "client_certificate"
  }
}
