package de.opennoodle.gallery.bench

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.BindException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Stands between the app and a server, so a test can take the server away in each of the ways it really goes away. */
internal class Forwarder(private val port: Int, private val target: Int) : AutoCloseable {
  enum class Mode { Forward, Refuse, Silent, Portal }

  /** What the app sent, as text. */
  val sent = CopyOnWriteArrayList<String>()
  private val open = CopyOnWriteArrayList<Socket>()
  private var server: ServerSocket? = null

  @Volatile var mode = Mode.Refuse
    set(value) {
      field = value
      if (value == Mode.Refuse) {
        server?.close()
        server = null
      }
      open.forEach { it.close() }
      open.clear()
      if (value != Mode.Refuse && server == null) listen()
    }

  private fun listen() {
    // The thread that waited on the last one may still hold the port for a moment.
    val deadline = System.currentTimeMillis() + 5_000
    var bound: ServerSocket? = null
    while (bound == null) {
      try {
        bound = ServerSocket().apply {
          reuseAddress = true
          bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
        }
      } catch (e: BindException) {
        if (System.currentTimeMillis() > deadline) throw e
        Thread.sleep(50)
      }
    }
    val listening: ServerSocket = bound
    server = listening
    thread(isDaemon = true) {
      while (true) {
        val client = try {
          listening.accept()
        } catch (_: IOException) {
          return@thread
        }
        open += client
        thread(isDaemon = true) { serve(client) }
      }
    }
  }

  private fun serve(client: Socket) {
    try {
      when (mode) {
        Mode.Forward -> {
          val upstream = Socket(InetAddress.getByName("127.0.0.1"), target).also { open += it }
          thread(isDaemon = true) { copy(upstream.getInputStream(), client.getOutputStream()) }
          copy(client.getInputStream(), upstream.getOutputStream(), sent::add)
        }
        Mode.Portal -> {
          val page = "<html><form>Sign in to this Wi-Fi</form></html>"
          client.getInputStream().read(ByteArray(8192))
          val head = "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${page.length}\r\nConnection: close\r\n\r\n"
          client.getOutputStream().write((head + page).toByteArray())
          client.close()
        }
        Mode.Silent, Mode.Refuse -> Unit
      }
    } catch (_: IOException) {
      client.close()
    }
  }

  private fun copy(from: InputStream, to: OutputStream, see: (String) -> Unit = {}) {
    val buffer = ByteArray(16_384)
    try {
      while (true) {
        val count = from.read(buffer)
        if (count < 0) break
        see(String(buffer, 0, count, Charsets.ISO_8859_1))
        to.write(buffer, 0, count)
        to.flush()
      }
    } catch (_: IOException) {
    } finally {
      to.close()
    }
  }

  override fun close() {
    mode = Mode.Refuse
  }
}
