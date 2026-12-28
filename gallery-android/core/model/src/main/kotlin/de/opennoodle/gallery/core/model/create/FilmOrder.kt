package de.opennoodle.gallery.core.model.create

import de.opennoodle.gallery.core.model.RemoteId

/** What the server is to make a film of. [photos] in the order they are shown. */
class FilmOrder(
  val photos: List<RemoteId>,
  val shape: Film.Shape,
  val hold: Double,
  /** Names the file. What the film shows is [titlePicture]: a PNG in its shape, with nothing behind the letters. */
  val title: String = "",
  val titlePicture: ByteArray? = null,
  val music: ByteArray? = null,
  /** Of music that is a loop. An own song plays once. */
  val loopSamples: Int? = null,
  /** Which part of each video is shown. A server without `Capability.FilmVideos` takes none. */
  val clips: List<Clip> = emptyList(),
  /** Whether the videos are heard. */
  val clipSound: Boolean = true,
) {
  /** [start]: seconds into the [video]. */
  data class Clip(val video: RemoteId, val start: Double, val holds: Int)

  companion object {
    /** The largest music or title a server takes. */
    const val LARGEST_FILE = 40 * 1024 * 1024
  }
}

/** A film the server was asked for in the last days. */
data class MadeFilm(val id: RemoteId, val title: String, val stage: Stage) {
  sealed interface Stage {
    data object Making : Stage
    data object Failed : Stage

    /** It is this [video] of the library. */
    data class Ready(val video: RemoteId) : Stage
  }
}

/** Both fail with `AppError.Unsupported` on a server that makes no films. */
interface FilmServer {
  /** The newest first. */
  suspend fun films(): List<MadeFilm>

  /** Returns once the server has all it needs; the film takes minutes more. */
  suspend fun make(order: FilmOrder): MadeFilm
}
