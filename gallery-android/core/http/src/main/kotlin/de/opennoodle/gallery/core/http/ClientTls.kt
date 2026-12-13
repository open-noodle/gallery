package de.opennoodle.gallery.core.http

import java.net.InetAddress
import java.net.Socket
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509KeyManager
import javax.net.ssl.X509TrustManager

/** The certificate shown to the server it was chosen for; null when the user has chosen none. Read at each handshake. */
interface ClientCertificateSource {
  fun alias(): String?

  /** The [alias] was chosen for the server at [host] and [port]. Every other one is told there is none. */
  fun isFor(host: String, port: Int): Boolean

  fun chain(alias: String): Array<X509Certificate>?

  fun key(alias: String): PrivateKey?
}

/** TLS with the user's client certificate. On Android the default [trustManager] honours user-installed authorities. */
class ClientTls(
  private val certificates: ClientCertificateSource,
  val trustManager: X509TrustManager = defaultTrustManager(),
) {
  private class Factories(val withCertificate: SSLSocketFactory, val without: SSLSocketFactory)

  @Volatile private var current = factories()

  /** Call when the certificate changes, then drop the client's connections: a resumed session would keep the old one. */
  fun reload() {
    current = factories()
  }

  private fun factories() = Factories(factory(KeyManager()), factory(null))

  private fun factory(keys: KeyManager?): SSLSocketFactory =
    SSLContext.getInstance("TLS").apply { init(keys?.let { arrayOf(it) }, arrayOf(trustManager), SecureRandom()) }.socketFactory

  /** The client names the host here, before the handshake, so the choice does not depend on what a handshake reports. */
  private fun factoryFor(host: String, port: Int) = if (certificates.isFor(host, port)) current.withCertificate else current.without

  val socketFactory: SSLSocketFactory = object : SSLSocketFactory() {
    override fun getDefaultCipherSuites(): Array<String> = current.without.defaultCipherSuites
    override fun getSupportedCipherSuites(): Array<String> = current.without.supportedCipherSuites
    override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
      factoryFor(host, port).createSocket(s, host, port, autoClose)
    override fun createSocket(host: String, port: Int): Socket = factoryFor(host, port).createSocket(host, port)
    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
      factoryFor(host, port).createSocket(host, port, localHost, localPort)
    override fun createSocket(): Socket = current.without.createSocket()
    override fun createSocket(host: InetAddress, port: Int): Socket = current.without.createSocket(host, port)
    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
      current.without.createSocket(address, port, localAddress, localPort)
  }

  private inner class KeyManager : X509KeyManager {
    override fun chooseClientAlias(keyTypes: Array<String>?, issuers: Array<Principal>?, socket: Socket?) = certificates.alias()
    override fun getClientAliases(keyType: String?, issuers: Array<Principal>?) = certificates.alias()?.let { arrayOf(it) }
    override fun getCertificateChain(alias: String): Array<X509Certificate>? = certificates.chain(alias)
    override fun getPrivateKey(alias: String): PrivateKey? = certificates.key(alias)
    override fun getServerAliases(keyType: String?, issuers: Array<Principal>?): Array<String>? = null
    override fun chooseServerAlias(keyType: String?, issuers: Array<Principal>?, socket: Socket?): String? = null
  }

  companion object {
    fun defaultTrustManager(): X509TrustManager =
      TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(null as KeyStore?) }
        .trustManagers.filterIsInstance<X509TrustManager>().first()
  }
}
