package de.opennoodle.gallery.feature.incoming

import kotlinx.serialization.Serializable

/** What another app asked for: to upload its files, or to show one. */
@Serializable
enum class Purpose { Upload, View }

/** Why a file that was handed over is not uploaded. */
@Serializable
enum class Problem { NotMedia, Unreadable, TooLarge }

/**
 * One file another app handed over, as it is kept here: a copy, read while the sender still allowed it. [name] is the sender's,
 * cleaned ([IncomingRules.nameOf]); [task] the upload asked for it.
 */
@Serializable
data class IncomingFile(
  val index: Int,
  val name: String,
  val type: String,
  val size: Long?,
  val problem: Problem? = null,
  val task: String? = null,
  /** When the sender's file last changed, where its provider says. */
  val modifiedAt: Long? = null,
  /** Seen to end well; its copy is gone then. */
  val uploaded: Boolean = false,
) {
  val isVideo: Boolean get() = type.startsWith("video/")
}

/** Where the uploads go besides the timeline. */
@Serializable
data class Target(val kind: Kind, val id: String, val name: String) {
  @Serializable
  enum class Kind { Album, Space }
}

/** What one hand-over brought. Until [ready] the files are being copied. */
@Serializable
data class Batch(
  val id: String,
  val purpose: Purpose,
  val createdAt: Long,
  val files: List<IncomingFile> = emptyList(),
  val ready: Boolean = false,
  val target: Target? = null,
  /** More than this app takes at once were handed over; the rest were left. */
  val leftOut: Int = 0,
  /** Its page was left: it goes once nothing of it is on its way. */
  val closed: Boolean = false,
)
