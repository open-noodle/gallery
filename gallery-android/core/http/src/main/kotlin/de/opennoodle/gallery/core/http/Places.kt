package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.model.AppError
import kotlinx.coroutines.flow.Flow
import okhttp3.Connection
import okhttp3.Dns
import okhttp3.HttpUrl
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import javax.net.SocketFactory

/** What the device knows about its network. */
interface NetworkState {
  /** Emits when the network the app uses comes, goes or becomes another one. */
  val changes: Flow<Unit>

  fun isConnected(): Boolean

  /** The same on every visit to the same network, as far as that can be told, and current when asked; null without one. */
  fun fingerprint(): String?
}

/**
 * What may be sent where. https proves who answers; a loopback address is this device. Plain http does not: on another
 * network another machine may have the same private address, so what is secret goes there only on a network where the
 * address was verified before ([allowPrivate][guard]), on a connection opened on that network, and not if the network has
 * changed since.
 */
class Places(private val network: NetworkState, private val dns: Dns) {
  val sockets = PlacedSockets(::place)

  fun place(): String? = network.fingerprint()?.ifEmpty { null }

  fun isSafe(url: HttpUrl) = url.isHttps || url.isLoopback

  /** By its name or by what it resolves to. Asks a name server. */
  @Throws(IOException::class)
  fun isPrivate(url: HttpUrl): Boolean = !isSafe(url) && (isPrivateHost(url.host) || dns.lookup(url.host).any(::isPrivate))

  /** How a verified address is remembered; null where it cannot be verified. */
  fun entry(url: HttpUrl, place: String?): String? = if (isSafe(url)) url.origin else place?.let { "${url.origin} $it" }

  fun unavailable(why: String, cause: Throwable? = null) =
    ServerUnavailable(if (network.isConnected()) AppError.Unreachable else AppError.Offline, why, cause)

  /** Null when it may go out. [stillValid] is asked too. */
  fun guard(place: String?, allowPrivate: Boolean, stillValid: () -> Boolean = { true }) = Guard { url, connection ->
    when {
      !stillValid() -> Refused(ServerUnavailable(AppError.Unauthorized, "the session is over"))
      isSafe(url) -> null
      else -> objection(url, connection, place, allowPrivate)
    }
  }

  private fun objection(url: HttpUrl, connection: Connection?, place: String?, allowPrivate: Boolean): IOException? {
    val moved = place == null || place() != place || (connection != null && (connection.socket() as? PlacedSockets.Placed)?.place != place)
    if (moved) {
      // Opened elsewhere: no one else gets it from the pool either.
      connection?.socket()?.close()
      return Refused(unavailable("the network changed"))
    }
    // Behind a proxy the address is the proxy's.
    val remote = connection?.route()?.takeIf { it.proxy.type() == Proxy.Type.DIRECT }?.socketAddress?.address
    val isPrivate = isPrivateHost(url.host) || (remote != null && isPrivate(remote))
    return if (isPrivate && !allowPrivate) Refused(ServerUnavailable(AppError.UnverifiedNetwork, "a new network")) else null
  }

  /** For a web socket, which no network interceptor sees: connects on [place] alone, and to a private address only if allowed. */
  fun pinned(url: HttpUrl, place: String?, allowPrivate: Boolean): SocketFactory = object : SocketFactory() {
    override fun createSocket(): Socket = object : Socket() {
      override fun connect(endpoint: SocketAddress?, timeout: Int) {
        if (!isSafe(url)) {
          if (place == null || place() != place) throw Refused(unavailable("the network changed"))
          val address = (endpoint as? InetSocketAddress)?.address
          if (!allowPrivate && (address == null || isPrivate(address))) {
            throw Refused(ServerUnavailable(AppError.UnverifiedNetwork, "a new network"))
          }
        }
        super.connect(endpoint, timeout)
      }
    }

    override fun createSocket(host: String?, port: Int): Socket = throw UnsupportedOperationException()
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = throw UnsupportedOperationException()
    override fun createSocket(host: InetAddress?, port: Int): Socket = throw UnsupportedOperationException()
    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
      throw UnsupportedOperationException()
  }
}

/** The request was not sent, or its answer was not the server's. */
class ServerUnavailable(val error: AppError, message: String, cause: Throwable? = null) : IOException(message, cause)
