package de.opennoodle.gallery.core.rest.activity

import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.Page
import de.opennoodle.gallery.core.api.ServerList
import de.opennoodle.gallery.core.api.ServerLists
import de.opennoodle.gallery.core.api.ServerUser
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.http.ApiRequest
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.collections.user
import de.opennoodle.gallery.core.rest.id
import de.opennoodle.gallery.core.rest.json
import de.opennoodle.gallery.core.rest.rows
import de.opennoodle.gallery.core.rest.text
import de.opennoodle.gallery.core.rest.time
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

enum class ActivityType { Comment, Like }

/** What somebody said or liked: of a photo in [album] where there is an [asset], else of the album. */
@Serializable
data class Activity(
  val id: RemoteId,
  val album: RemoteId,
  val asset: RemoteId? = null,
  val type: ActivityType,
  val text: String = "",
  val createdAt: Long = 0,
  /** Null for an account that is not said. */
  val user: ServerUser? = null,
)

/** Likes and comments of albums. Every server has them. */
interface Activities {
  /** Oldest first. All of the album's, those of its photos too, or those of one photo. */
  fun of(album: RemoteId, asset: RemoteId? = null): ServerList<List<Activity>>

  // Each begins at once and goes on whatever becomes of the caller. What the server has confirmed is in the lists then.

  fun comment(album: RemoteId, asset: RemoteId?, text: String): Deferred<AppError?>

  /** Once each: the server answers a second one with the first. */
  fun like(album: RemoteId, asset: RemoteId?): Deferred<AppError?>

  fun remove(activity: Activity): Deferred<AppError?>
}

/** The viewer's like of exactly this, and not of something in it. */
fun List<Activity>.likeOf(viewer: RemoteId?, asset: RemoteId?): Activity? =
  if (viewer == null) null else firstOrNull { it.type == ActivityType.Like && it.user?.id == viewer && it.asset == asset }

/** Read by hand, as everything that older servers answer too. */
class LiveActivities(
  private val scope: CoroutineScope,
  private val sessions: SessionPort,
  private val lists: ServerLists,
  private val log: (String, AppError) -> Unit = { _, _ -> },
  private val transport: (Session) -> HttpTransport,
) : Activities {
  /** Those that were asked for, by album. What belongs to which is [shows]'s to say. */
  private val known = HashMap<RemoteId, HashMap<RemoteId?, ServerList<List<Activity>>>>()

  override fun of(album: RemoteId, asset: RemoteId?): ServerList<List<Activity>> = synchronized(known) {
    known.getOrPut(album) { HashMap() }.getOrPut(asset) {
      lists.get("activities:$album:${asset ?: ""}", setOf("activities:$album"), ListSerializer(Activity.serializer()), eachVisit = true) { session ->
        val query = listOf("albumId" to album, "assetId" to asset)
        Page(transport(session).rows(PATH, query).mapNotNull { activity(it, album) })
      }
    }
  }

  override fun comment(album: RemoteId, asset: RemoteId?, text: String): Deferred<AppError?> = create(album, asset, ActivityType.Comment, text.trim())

  override fun like(album: RemoteId, asset: RemoteId?): Deferred<AppError?> = create(album, asset, ActivityType.Like, null)

  private fun create(album: RemoteId, asset: RemoteId?, type: ActivityType, text: String?) = begin { session ->
    val body = JsonObject(buildMap {
      put("albumId", JsonPrimitive("$album"))
      asset?.let { put("assetId", JsonPrimitive("$it")) }
      put("type", JsonPrimitive(type.name.lowercase()))
      text?.let { put("comment", JsonPrimitive(it)) }
    })
    run(session, album, { transport(session).json("POST", PATH, body) }) { answer ->
      val made = (answer as? JsonObject)?.let { activity(it, album) }
      // Made, and not to be read: the lists are read again all the same.
      patch(album) { of, before -> if (made != null && shows(of, made)) before.filter { it.id != made.id } + made else before }
    }
  }

  override fun remove(activity: Activity): Deferred<AppError?> = begin { session ->
    run(session, activity.album, {
      try {
        transport(session).execute(ApiRequest("DELETE", PATH + "${activity.id}"))
      } catch (e: AppException) {
        if (e.error != AppError.Gone) throw e
      }
    }) { patch(activity.album) { _, before -> before.filter { it.id != activity.id } } }
  }

  private fun shows(asset: RemoteId?, activity: Activity) = asset == null || asset == activity.asset

  private suspend fun patch(album: RemoteId, change: (RemoteId?, List<Activity>) -> List<Activity>) {
    val all = synchronized(known) { known[album]?.toMap().orEmpty() }
    for ((asset, list) in all) list.patch { change(asset, it) }
  }

  private fun begin(work: suspend (Session) -> AppError?): Deferred<AppError?> {
    // The session that asked, even if it is over by the time this runs.
    val session = (sessions.state.value as? SessionState.Active)?.session
    return scope.async { if (session == null) AppError.Unauthorized else work(session)?.also { log("activity", it) } }
  }

  private suspend fun <T> run(session: Session, album: RemoteId, ask: suspend () -> T, commit: suspend (T) -> Unit): AppError? = try {
    if (sessions.run(session, ask, commit) == Outcome.Committed) null else AppError.Unauthorized
  } catch (e: CancellationException) {
    throw e
  } catch (e: AppException) {
    // Somebody may have turned it off, or taken it away.
    lists.invalidate("activities:$album")
    e.error
  } catch (e: Exception) {
    AppError.Bug(e)
  }

  private companion object {
    val PATH = listOf("activities")

    /** A kind this version does not know is left out. */
    fun activity(json: JsonObject, album: RemoteId): Activity? {
      val type = when (json.text("type")) {
        "comment" -> ActivityType.Comment
        "like" -> ActivityType.Like
        else -> return null
      }
      return Activity(
        json.id("id") ?: return null, album, json.id("assetId"), type, ServerText.page(json.text("comment")), json.time("createdAt") ?: 0,
        (json["user"] as? JsonObject)?.let(::user),
      )
    }
  }
}
