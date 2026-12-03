package de.opennoodle.gallery.app.cast

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream

/**
 * One message of the Cast channel (CASTV2: `cast_channel.proto`, `CastMessage`), the part the Flutter app's `cast` package uses:
 * text payloads, which are JSON. A binary payload, which only device authentication uses, is kept as nothing.
 */
data class CastMessage(val source: String, val destination: String, val namespace: String, val payload: String?)

/** The message's bytes as protobuf, and each with its length before it, as the receiver reads them. */
object CastWire {
  /** Socket messages are at most 1 MB (spec 4.6); the receiver's own are far smaller. */
  const val MOST = 1 shl 20

  fun encode(message: CastMessage): ByteArray {
    val out = ByteArrayOutputStream()
    varint(out, (1 shl 3).toLong())
    varint(out, 0) // CASTV2_1_0
    text(out, 2, message.source)
    text(out, 3, message.destination)
    text(out, 4, message.namespace)
    varint(out, (5 shl 3).toLong())
    varint(out, 0) // STRING
    message.payload?.let { text(out, 6, it) }
    return out.toByteArray()
  }

  /** Throws [IOException] on what is no message. */
  fun decode(bytes: ByteArray): CastMessage {
    var at = 0
    var source = ""
    var destination = ""
    var namespace = ""
    var payload: String? = null

    fun varint(): Long {
      var result = 0L
      var shift = 0
      while (true) {
        if (at >= bytes.size || shift > 63) throw IOException("cut varint")
        val b = bytes[at++].toInt()
        result = result or ((b and 0x7f).toLong() shl shift)
        if (b and 0x80 == 0) return result
        shift += 7
      }
    }

    fun chunk(): ByteArray {
      val length = varint()
      if (length < 0 || length > bytes.size - at) throw IOException("cut field")
      return bytes.copyOfRange(at, at + length.toInt()).also { at += length.toInt() }
    }

    while (at < bytes.size) {
      val tag = varint()
      val field = (tag ushr 3).toInt()
      when ((tag and 7).toInt()) {
        0 -> varint()
        1 -> at += 8
        2 -> {
          val value = chunk()
          when (field) {
            2 -> source = value.decodeToString()
            3 -> destination = value.decodeToString()
            4 -> namespace = value.decodeToString()
            6 -> payload = value.decodeToString()
          }
        }
        5 -> at += 4
        else -> throw IOException("unknown wire type")
      }
      if (at > bytes.size) throw IOException("cut field")
    }
    return CastMessage(source, destination, namespace, payload)
  }

  fun write(out: OutputStream, message: CastMessage) {
    val body = encode(message)
    val framed = ByteArray(4 + body.size)
    framed[0] = (body.size ushr 24).toByte()
    framed[1] = (body.size ushr 16).toByte()
    framed[2] = (body.size ushr 8).toByte()
    framed[3] = body.size.toByte()
    body.copyInto(framed, 4)
    out.write(framed)
    out.flush()
  }

  /**
   * The next whole message, however the bytes were cut on their way (the Dart package takes each read for one message). Null at
   * the end of the stream.
   */
  fun read(input: DataInputStream): CastMessage? {
    val length = try {
      input.readInt()
    } catch (_: EOFException) {
      return null
    }
    if (length < 0 || length > MOST) throw IOException("message of $length bytes")
    val body = ByteArray(length)
    input.readFully(body)
    return decode(body)
  }

  private fun varint(out: ByteArrayOutputStream, value: Long) {
    var v = value
    while (v and 0x7fL.inv() != 0L) {
      out.write(((v and 0x7f) or 0x80).toInt())
      v = v ushr 7
    }
    out.write(v.toInt())
  }

  private fun text(out: ByteArrayOutputStream, field: Int, value: String) {
    val bytes = value.encodeToByteArray()
    varint(out, ((field shl 3) or 2).toLong())
    varint(out, bytes.size.toLong())
    out.write(bytes)
  }
}
