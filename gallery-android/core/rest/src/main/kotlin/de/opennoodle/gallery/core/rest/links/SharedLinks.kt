package de.opennoodle.gallery.core.rest.links

import de.opennoodle.gallery.core.api.AssetFacts
import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.Page
import de.opennoodle.gallery.core.api.ServerList
import de.opennoodle.gallery.core.api.ServerLists
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.http.ApiRequest
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.bool
import de.opennoodle.gallery.core.rest.id
import de.opennoodle.gallery.core.rest.int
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

/** What whoever made a link chooses about it. An empty text is none; [expiresAt] null is never. */
@Serializable
data class LinkOptions(
  val description: String = "",
  val password: String = "",
  val slug: String = "",
  /** Epoch milliseconds. */
  val expiresAt: Long? = null,
  val allowUpload: Boolean = false,
  val allowDownload: Boolean = true,
  val showMetadata: Boolean = true,
) {
  /** An original shows everything about a photo, so there is no download without metadata. */
  val mayDownload: Boolean get() = allowDownload && showMetadata
}

/**
 * A link before it is made. [space]: it is made from there, by one who may, and covers what the space shows (#1018). The last
 * [contributed] of [assets] are other members', which is said before it is made; how many an [album] holds only the server knows.
 */
data class LinkDraft(
  val assets: List<RemoteId>,
  val album: RemoteId? = null,
  val space: RemoteId? = null,
  val contributed: Int = 0,
  val options: LinkOptions = LinkOptions(),
) {
  companion object {
    fun of(selection: List<AssetFacts>, viewer: RemoteId?, space: RemoteId? = null): LinkDraft {
      val (own, others) = selection.filter { it.isServerPhoto }.partition { it.owner == viewer }
      val inOrder = if (space == null) selection.filter { it.isServerPhoto } else own + others
      return LinkDraft(inOrder.mapNotNull { it.ref.remote }, null, space, if (space == null) 0 else others.count { it.ref.remote != null })
    }
  }
}

/** A link of the viewer's, as the server has it. Nobody else sees this, [password] included. */
@Serializable
data class SharedLink(
  val id: RemoteId,
  val key: String,
  val isOfAlbum: Boolean = false,
  val album: String? = null,
  /** Null where it has none, or it is not known. */
  val photos: Int? = null,
  val thumbnail: RemoteId? = null,
  val options: LinkOptions = LinkOptions(),
  val createdAt: Long = 0,
) {
  fun isExpired(now: Long): Boolean = options.expiresAt?.let { it <= now } ?: false

  fun address(server: String, externalDomain: String?): String = linkAddress(key, options.slug, server, externalDomain)

  /** As a screen shows it. [LinkOptions.description] is what is edited. */
  val description: String get() = ServerText.line(options.description)
}

/** [externalDomain] is what the server's administrator has set for links. */
fun linkAddress(key: String, slug: String?, server: String, externalDomain: String?): String {
  val base = (externalDomain?.ifBlank { null } ?: server).trimEnd('/')
  return ServerText.line(if (slug.isNullOrEmpty()) "$base/share/$key" else "$base/s/$slug")
}

class LinkResult(val error: AppError? = null, val link: SharedLink? = null) {
  val isSuccess: Boolean get() = error == null
}

/** The server's only other trouble with a link it would otherwise take, and the words it says it with. */
fun isSlugTaken(error: AppError?): Boolean = error == AppError.Validation("Failed to save shared link")

interface SharedLinks {
  val all: ServerList<List<SharedLink>>

  /** A link made from a space needs a server that knows such links; another takes the viewer's own photos alone. */
  val knowsSpaces: Boolean

  // Each begins at once and goes on whatever becomes of the caller. What the server has confirmed is in [all] then.

  fun create(draft: LinkDraft): Deferred<LinkResult>

  /** Sends what is different in [options]. */
  fun edit(link: SharedLink, options: LinkOptions): Deferred<LinkResult>

  fun delete(link: RemoteId): Deferred<LinkResult>
}

/** Read by hand, as everything that older servers answer too. */
class LiveSharedLinks(
  private val scope: CoroutineScope,
  private val sessions: SessionPort,
  private val lists: ServerLists,
  private val capabilities: () -> Capabilities,
  private val log: (String, AppError) -> Unit = { _, _ -> },
  private val transport: (Session) -> HttpTransport,
) : SharedLinks {
  override val all: ServerList<List<SharedLink>> = lists.get(TOPIC, setOf(TOPIC), ListSerializer(SharedLink.serializer()), eachVisit = true) { session ->
    Page(transport(session).rows(PATH).mapNotNull(::link))
  }

  override val knowsSpaces: Boolean get() = Capability.SpaceLinks in capabilities()

  override fun create(draft: LinkDraft): Deferred<LinkResult> = begin("create") { session ->
    val known = knowsSpaces
    val own = if (draft.space == null || known) draft.assets else draft.assets.dropLast(draft.contributed)
    if (draft.album == null && own.isEmpty()) return@begin LinkResult(AppError.Unsupported)
    val body = bodyOf(draft.copy(assets = own, space = draft.space.takeIf { known }))
    var made: SharedLink? = null
    val answer = run(session, { transport(session).json("POST", PATH, body) }) { answer ->
      made = (answer as? JsonObject)?.let(::link)
      made?.let { link -> all.patch { before -> listOf(link) + before.filter { it.id != link.id } } }
    }
    // Made, and not to be read: the list will have it.
    LinkResult(answer ?: AppError.Unreachable.takeIf { made == null }, made)
  }

  override fun edit(link: SharedLink, options: LinkOptions): Deferred<LinkResult> = begin("edit") { session ->
    val body = changes(link.options, options)
    var changed: SharedLink? = null
    val error = run(session, { transport(session).json("PATCH", PATH + "${link.id}", body) }) { answer ->
      // The answer names no album and no photos.
      val now = (answer as? JsonObject)?.let(::link)
      val next = link.copy(key = now?.key ?: link.key, options = now?.options ?: options.copy(allowDownload = options.mayDownload))
      changed = next
      all.patch { before -> before.map { if (it.id == link.id) next else it } }
    }
    LinkResult(error, changed)
  }

  override fun delete(link: RemoteId): Deferred<LinkResult> = begin("delete") { session ->
    LinkResult(
      run(session, {
        try {
          transport(session).execute(ApiRequest("DELETE", PATH + "$link"))
        } catch (e: AppException) {
          // Deleted elsewhere is deleted.
          if (e.error != AppError.Gone && e.error != AppError.Validation("Shared link not found")) throw e
        }
      }) { all.patch { before -> before.filter { it.id != link } } },
    )
  }

  private fun begin(what: String, work: suspend (Session) -> LinkResult): Deferred<LinkResult> {
    // The session that asked, even if it is over by the time this runs.
    val session = (sessions.state.value as? SessionState.Active)?.session
    return scope.async {
      val result = if (session == null) LinkResult(AppError.Unauthorized) else work(session)
      result.error?.let { log("link: $what", it) }
      result
    }
  }

  private suspend fun <T> run(session: Session, ask: suspend () -> T, commit: suspend (T) -> Unit): AppError? = try {
    if (sessions.run(session, ask, commit) == Outcome.Committed) null else AppError.Unauthorized
  } catch (e: CancellationException) {
    throw e
  } catch (e: AppException) {
    // Where the server refused, what is here may be out of date.
    lists.invalidate(TOPIC)
    e.error
  } catch (e: Exception) {
    AppError.Bug(e)
  }

  internal companion object {
    const val TOPIC = "shared-links"
    private val PATH = listOf("shared-links")

    fun bodyOf(draft: LinkDraft): JsonObject = JsonObject(buildMap {
      put("type", JsonPrimitive(if (draft.album != null) "ALBUM" else "INDIVIDUAL"))
      if (draft.album != null) put("albumId", JsonPrimitive("${draft.album}")) else put("assetIds", JsonArray(draft.assets.map { JsonPrimitive("$it") }))
      draft.space?.let { put("spaceId", JsonPrimitive("$it")) }
      val options = draft.options
      for ((name, text) in options.texts()) if (text.isNotEmpty()) put(name, JsonPrimitive(text))
      options.expiresAt?.let { put("expiresAt", JsonPrimitive("${Instant.ofEpochMilli(it)}")) }
      put("allowUpload", JsonPrimitive(options.allowUpload))
      put("allowDownload", JsonPrimitive(options.mayDownload))
      put("showMetadata", JsonPrimitive(options.showMetadata))
    })

    /**
     * The slug is always among them: left out, the server clears it. So is a download that metadata was taken from, which the server
     * would otherwise go on allowing.
     */
    fun changes(from: LinkOptions, to: LinkOptions): JsonObject = JsonObject(buildMap {
      val before = from.texts()
      for ((name, text) in to.texts()) if (text != before[name] || name == "slug") put(name, if (text.isEmpty()) JsonNull else JsonPrimitive(text))
      if (to.expiresAt != from.expiresAt) put("expiresAt", to.expiresAt?.let { JsonPrimitive("${Instant.ofEpochMilli(it)}") } ?: JsonNull)
      if (to.allowUpload != from.allowUpload) put("allowUpload", JsonPrimitive(to.allowUpload))
      if (to.mayDownload != from.allowDownload) put("allowDownload", JsonPrimitive(to.mayDownload))
      if (to.showMetadata != from.showMetadata) put("showMetadata", JsonPrimitive(to.showMetadata))
    })

    private fun LinkOptions.texts() = mapOf("description" to description, "password" to password, "slug" to slug)

    /** A permission that is not there is none. */
    fun link(json: JsonObject): SharedLink? {
      val album = json["album"] as? JsonObject
      val isOfAlbum = json.text("type") == "ALBUM"
      val assets = json.rows("assets")
      return SharedLink(
        json.id("id") ?: return null, json.text("key") ?: return null, isOfAlbum, album?.text("albumName")?.let(ServerText::line),
        if (isOfAlbum) album?.int("assetCount") else (json["assets"] as? JsonArray)?.size,
        if (isOfAlbum) album?.id("albumThumbnailAssetId") else assets.firstOrNull()?.id("id"),
        LinkOptions(
          json.text("description").orEmpty(), json.text("password").orEmpty(), json.text("slug").orEmpty(), json.time("expiresAt"),
          json.bool("allowUpload") ?: false, json.bool("allowDownload") ?: false, json.bool("showMetadata") ?: false,
        ),
        json.time("createdAt") ?: 0,
      )
    }
  }
}
