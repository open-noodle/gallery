package de.opennoodle.gallery.core.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.util.UUID

/** A server id. Two longs, because a library holds hundreds of thousands of them in arrays. */
@Serializable(with = RemoteIdSerializer::class)
data class RemoteId(val high: Long, val low: Long) {
  override fun toString(): String = UUID(high, low).toString()

  companion object {
    private val uuid = Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")

    /** Null for anything but a full UUID. [UUID.fromString] alone accepts shortened groups and would change the id. */
    fun parse(text: String): RemoteId? =
      if (uuid.matches(text)) UUID.fromString(text).let { RemoteId(it.mostSignificantBits, it.leastSignificantBits) } else null
  }
}

internal object RemoteIdSerializer : KSerializer<RemoteId> {
  override val descriptor = PrimitiveSerialDescriptor("RemoteId", PrimitiveKind.STRING)
  override fun serialize(encoder: Encoder, value: RemoteId) = encoder.encodeString(value.toString())
  override fun deserialize(decoder: Decoder): RemoteId =
    RemoteId.parse(decoder.decodeString()) ?: throw SerializationException("not a UUID")
}

/**
 * A MediaStore row. [storeVersion] is `MediaStore.getVersion()` of [volume]: ids are only comparable within one version,
 * since a reindexed store hands them out again.
 */
@Serializable
data class DeviceKey(val volume: String, val storeVersion: String, val id: Long)

/**
 * Identity of a row on screen. A row gets it when it is first stored and keeps it when a device photo turns out to be,
 * or becomes, a server one. The database decides how it is made.
 */
@Serializable
data class RowKey(val high: Long, val low: Long)

/**
 * One photo or video. Two refs are equal when they are the same row, so a selection or a scroll anchor taken before an
 * upload still points at the photo after it.
 */
@Serializable
class AssetRef(val row: RowKey, val remote: RemoteId? = null, val device: DeviceKey? = null) {
  init {
    require(remote != null || device != null) { "an asset is on the server, on the device, or both" }
  }

  val isMerged: Boolean get() = remote != null && device != null

  /** The same row once the server knows it. */
  fun uploadedAs(remote: RemoteId): AssetRef {
    require(this.remote == null || this.remote == remote) { "a row never changes its server asset" }
    return AssetRef(row, remote, device)
  }

  override fun equals(other: Any?) = other is AssetRef && other.row == row
  override fun hashCode() = row.hashCode()
  override fun toString() = "AssetRef($row, remote=$remote, device=$device)"
}
