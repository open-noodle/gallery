package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.DeviceKey
import java.io.File
import java.io.OutputStream
import kotlinx.serialization.Serializable

/** Adds files to the photos of this phone. Nothing is overwritten: a taken name gets a number. */
interface DeviceLibrary {
  /** A new file in `DCIM/Immich`, which nobody sees before it is [published][NewDeviceFile.publish]. */
  suspend fun create(name: String, type: String?, isVideo: Boolean): NewDeviceFile
}

interface NewDeviceFile {
  fun open(): OutputStream

  /** Shows it. Its key in the media store. */
  suspend fun publish(): DeviceKey

  /** As if it had never been. */
  suspend fun discard()
}

/** What is shared with another app. A setting (appendix C, Preferences), so the names stay. */
@Serializable
enum class ShareQuality {
  Original,

  /** A picture of the size of a screen. Videos have none and go as they are. */
  Preview,
}

/** One file for the other app. */
sealed interface SharedFile {
  val name: String

  /** The phone's own, by its address in the media store. */
  data class OnDevice(val key: DeviceKey, val isVideo: Boolean, override val name: String) : SharedFile

  /** A copy in the app's cache, which needs a grant to be read. */
  data class Copy(val file: File, val type: String?) : SharedFile {
    override val name: String get() = file.name
  }
}

/** The long press offers a choice only where there is one. */
fun shareQualities(photos: Collection<AssetFacts>): List<ShareQuality> =
  ShareQuality.entries.filter { it == ShareQuality.Original || photos.any { photo -> photo.kind != AssetKind.Video } }
