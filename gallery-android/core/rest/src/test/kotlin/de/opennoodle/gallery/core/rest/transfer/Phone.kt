package de.opennoodle.gallery.core.rest.transfer

import de.opennoodle.gallery.core.api.DeviceAccess
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.DeviceCatalogPort
import de.opennoodle.gallery.core.api.DeviceLibrary
import de.opennoodle.gallery.core.api.FileVersion
import de.opennoodle.gallery.core.api.HashStatus
import de.opennoodle.gallery.core.api.IndexPhase
import de.opennoodle.gallery.core.api.IndexStatus
import de.opennoodle.gallery.core.api.NewDeviceFile
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.DeviceKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** The phone's media store, and the index over it. */
internal class Phone : DeviceLibrary, DeviceCatalogPort {
  // Several downloads at once write here from threads of their own, as the media store takes them.
  val files = ConcurrentHashMap<DeviceKey, Pair<String, ByteArray>>()
  val pending = CopyOnWriteArrayList<String>()
  val checksums = ConcurrentHashMap<DeviceKey, ByteArray>()
  val indexed: MutableSet<DeviceKey> = ConcurrentHashMap.newKeySet()
  var full = false
  var edited = false

  override suspend fun create(name: String, type: String?, isVideo: Boolean) = object : NewDeviceFile {
    private val bytes = ByteArrayOutputStream()

    init {
      pending += name
    }

    override fun open(): OutputStream = if (!full) bytes else object : OutputStream() {
      override fun write(b: Int) = throw IOException("write failed: ENOSPC (No space left on device)")
    }

    override suspend fun publish(): DeviceKey {
      pending -= name
      return device(name).also { files[it] = name + (if (isVideo) " video" else "") to bytes.toByteArray() }
    }

    override suspend fun discard() {
      pending -= name
    }
  }

  override val access = MutableStateFlow(DeviceAccess.None)
  override val index = MutableStateFlow(IndexStatus(DeviceAccess.None, IndexPhase.Unknown, null, 0, emptySet()))
  override val hashing: Flow<HashStatus> = emptyFlow()
  override fun albums(account: AccountKey?): Flow<List<DeviceAlbum>> = emptyFlow()
  override suspend fun choose(account: AccountKey, choices: Map<DeviceAlbumId, AlbumSelection>) = Unit
  override suspend fun refresh() {
    indexed += files.keys
  }

  override suspend fun retryFailed() = Unit
  override suspend fun currentVersion(key: DeviceKey) = files[key]?.let { FileVersion(it.second.size.toLong() + if (edited) 1 else 0, 1, 1) }
  override suspend fun storeChecksum(key: DeviceKey, version: FileVersion, sha1: ByteArray): Boolean {
    check(key in indexed) { "there is no row to store it with" }
    checksums[key] = sha1
    return true
  }

  override suspend fun rememberUploaded(key: DeviceKey, sha1: ByteArray) = Unit

  companion object {
    fun device(name: String) = DeviceKey("external_primary", "1", name.hashCode().toLong())
  }
}
