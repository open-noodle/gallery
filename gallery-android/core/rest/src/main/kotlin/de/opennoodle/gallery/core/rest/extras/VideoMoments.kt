package de.opennoodle.gallery.core.rest.extras

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.ApiCaller
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.floor

// The moments a person is seen in a video (specs/2026-10-31-video-face-frames-design.md, Phase 3). Nothing of it is synced: the faces
// of a video and their sightings are asked for when the video is open.

/** Where a face was in the frame at one moment, as fractions of the frame. */
data class MomentBox(val x1: Float, val y1: Float, val x2: Float, val y2: Float) {
  /** Left, top, right and bottom in a picture of [width] and [height]. */
  fun within(width: Float, height: Float) = floatArrayOf(x1 * width, y1 * height, x2 * width, y2 * height)
}

/** One moment [face] was seen: [time] in seconds on the player's timeline, as the server listed it. */
data class VideoMoment(val face: RemoteId, val time: Double, val score: Double, val isBest: Boolean, val box: MomentBox) {
  /** Unique across faces: two faces of one person can be seen at the same time. */
  val key: String get() = "$face:$time"

  val positionMs: Long get() = Math.round(time * 1000)
}

/** Somebody with a face in a video: [faces] are theirs there. */
class MomentPerson(val person: RemoteId, val name: String, val faces: List<RemoteId>)

/** The video's faces by the person each belongs to, in the server's order; faces of nobody are left out. */
suspend fun peopleInVideo(caller: ApiCaller, asset: RemoteId): List<MomentPerson> {
  val faces = caller.fetch<List<Face>>("GET", listOf("faces"), listOf("id" to "$asset"))
  val byPerson = LinkedHashMap<RemoteId, Pair<String, MutableList<RemoteId>>>()
  for (face in faces) {
    val person = face.person ?: continue
    val personId = RemoteId.parse(person.id) ?: continue
    val faceId = RemoteId.parse(face.id) ?: continue
    byPerson.getOrPut(personId) { person.name.orEmpty() to mutableListOf() }.second += faceId
  }
  return byPerson.map { (person, named) -> MomentPerson(person, named.first, named.second) }
}

/**
 * Whether the server lists moments, which a face it just listed tells: only a server without the route says it has none. Fails
 * with an [AppException] when the server did not answer.
 */
suspend fun listsMoments(caller: ApiCaller, face: RemoteId): Boolean = try {
  caller.send("GET", listOf("faces", "$face", "sightings"))
  true
} catch (e: AppException) {
  when (e.error) {
    AppError.Unsupported -> false
    AppError.Gone, AppError.Forbidden, is AppError.Validation -> true
    else -> throw e
  }
}

/**
 * Every moment of [faces], in time order. A face whose moments cannot be read gives none; when none could be read because the server
 * did not answer, that is the answer ([AppException]).
 */
suspend fun momentsOf(caller: ApiCaller, faces: List<RemoteId>): List<VideoMoment> = coroutineScope {
  val read = faces.map { face ->
    async {
      try {
        Result.success(caller.fetch<Sightings>("GET", listOf("faces", "$face", "sightings")).sightings.map { it.momentOf(face) })
      } catch (e: CancellationException) {
        throw e
      } catch (e: AppException) {
        Result.failure(e)
      }
    }
  }.awaitAll()
  val away = read.mapNotNull { (it.exceptionOrNull() as? AppException)?.takeIf { e -> e.error == AppError.Offline || e.error == AppError.Unreachable } }
  if (read.isNotEmpty() && away.size == read.size) throw away.first()
  mergeMoments(read.map { it.getOrDefault(emptyList()) })
}

fun mergeMoments(perFace: List<List<VideoMoment>>): List<VideoMoment> = perFace.flatten().sortedBy { it.time }

/** The one moment a row stars: each face has a best view, and the row stars the one the detector was surest of. */
fun starredMoment(moments: List<VideoMoment>): String? = moments.filter { it.isBest }.maxByOrNull { it.score }?.key

/** `0:42`, or `1:02:05` past an hour: how the player shows a time. */
fun momentTime(seconds: Double): String {
  val whole = floor(seconds).toLong()
  val hours = whole / 3600
  val minutes = whole % 3600 / 60
  val secs = whole % 60
  return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, secs) else "%d:%02d".format(minutes, secs)
}

/** The player has moved away from the moment a face box marks: a scrub, not the seek that placed it. */
fun hasLeftMoment(positionMs: Long, time: Double): Boolean = abs(positionMs / 1000.0 - time) > LEFT_AFTER_S

private const val LEFT_AFTER_S = 2.0

@Serializable
private class Face(val id: String, val person: Person? = null) {
  @Serializable
  class Person(val id: String, val name: String? = null)
}

@Serializable
private class Sightings(val sightings: List<Sighting> = emptyList())

@Serializable
private class Sighting(val time: Double, val score: Double = 0.0, val isBest: Boolean = false, val box: Box) {
  @Serializable
  class Box(val x1: Float, val y1: Float, val x2: Float, val y2: Float)

  fun momentOf(face: RemoteId) = VideoMoment(face, time, score, isBest, MomentBox(box.x1, box.y1, box.x2, box.y2))
}
