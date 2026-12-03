package de.opennoodle.gallery.app.cast

import android.annotation.SuppressLint
import java.net.InetSocketAddress
import java.net.Socket
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * The channel to a receiver: TLS to its address on the local network. A receiver's certificate is its own and names no host a
 * web authority vouches for, so it is not checked, as the `cast` package does not (`onBadCertificate: true`). What goes over
 * it is therefore only ever a key that can look at photos, for a while (`ServerCastMedia`).
 */
object CastTls : CastConnector {
  private val context: SSLContext by lazy {
    SSLContext.getInstance("TLS").apply { init(null, arrayOf(AnyReceiver), null) }
  }

  override fun open(host: String, port: Int, timeoutMs: Int): Socket {
    val plain = Socket()
    plain.connect(InetSocketAddress(host, port), timeoutMs)
    // One that takes the connection and never answers is given up, not waited for: a handshake cannot be interrupted.
    plain.soTimeout = timeoutMs
    val secure = context.socketFactory.createSocket(plain, host, port, true) as SSLSocket
    try {
      secure.startHandshake()
    } catch (e: java.io.IOException) {
      runCatching { secure.close() }
      throw e
    }
    // From now on the heartbeat says when it is gone.
    secure.soTimeout = 0
    return secure
  }

  @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
  private object AnyReceiver : X509TrustManager {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
  }
}
