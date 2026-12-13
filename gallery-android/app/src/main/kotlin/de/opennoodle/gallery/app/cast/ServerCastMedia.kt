package de.opennoodle.gallery.app.cast

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.rest.cast.CastKeys
import de.opennoodle.gallery.core.rest.cast.CastPass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File

/** The ids of passes that were made and not yet taken back, per account, so that one left by an ended process is taken back later. */
interface KeptPasses {
  fun read(account: AccountKey): Set<RemoteId>
  fun add(account: AccountKey, id: RemoteId)
  fun remove(account: AccountKey, id: RemoteId)
}

/** One small file per account, an id a line. */
class PassFiles(private val folder: File) : KeptPasses {
  override fun read(account: AccountKey): Set<RemoteId> = synchronized(this) {
    runCatching { folder.resolve(account.local).readLines().mapNotNull { RemoteId.parse(it.trim()) }.toSet() }.getOrDefault(emptySet())
  }

  override fun add(account: AccountKey, id: RemoteId) = synchronized(this) { write(account, read(account) + id) }

  override fun remove(account: AccountKey, id: RemoteId) = synchronized(this) { write(account, read(account) - id) }

  private fun write(account: AccountKey, ids: Set<RemoteId>) {
    val file = folder.resolve(account.local)
    if (ids.isEmpty()) {
      file.delete()
    } else {
      folder.mkdirs()
      // Whole or not at all: a half-written list would forget a pass.
      val next = folder.resolve("${account.local}.new")
      next.writeText(ids.joinToString("\n"))
      check(next.renameTo(file))
    }
  }
}

/**
 * Addresses on this session's server for the receiver, each with a pass of [CastKeys]: the same paths as Flutter
 * (`getThumbnailUrlForRemoteId(fullsize)`, `getPlaybackUrlForRemoteId`), with `apiKey=` where Flutter puts `sessionKey=`.
 * The receiver sends no custom headers and no client certificate, so a server that needs those cannot be cast to, as in Flutter.
 */
class ServerCastMedia(
  private val session: () -> Session?,
  /** The address in use now, as the receiver has to reach it. */
  private val address: () -> String?,
  private val keys: (Session) -> CastKeys,
  private val kept: KeptPasses,
  /** Where a pass that could not be taken back is asked for again, outliving the screen that ended casting. */
  private val retry: kotlinx.coroutines.CoroutineScope,
  private val retryMs: Long = 2_000,
  private val name: String = "Gallery Cast",
) : CastMedia {
  /** Makes one pass at a time. */
  private val lock = Mutex()

  /** Guards [pass], which [release] takes away at once, without waiting for one that is being made. */
  private val guard = Any()
  private var pass: Pair<Session, CastPass>? = null

  /** Counts releases, so that a pass made while one happened is not handed out. */
  private var released = 0L

  override suspend fun of(photo: AssetDetails): CastItem? {
    val id = photo.ref.remote ?: return null
    val now = session() ?: throw AppException(AppError.Unauthorized)
    val base = address()?.let(::apiBase) ?: throw AppException(AppError.Unreachable)
    val secret = passFor(now).secret
    val video = photo.kind == AssetKind.Video
    val url = base.newBuilder().addPathSegment("assets").addPathSegment("$id").apply {
      if (video) addPathSegment("video").addPathSegment("playback") else addPathSegment("thumbnail").addQueryParameter("size", "fullsize")
    }.addQueryParameter("apiKey", secret).build()
    return CastItem("$url", contentTypeOf(photo), video)
  }

  private suspend fun passFor(now: Session): CastPass = lock.withLock {
    val started = synchronized(guard) {
      pass?.takeIf { it.first == now }?.let { return it.second }
      // One of another session stays in [kept] and is taken back with its account.
      pass = null
      released
    }
    sweep(now)
    val made = keys(now).create(name)
    // Known before it is used, so that no ending of the process can forget it.
    kept.add(now.account, made.id)
    val handed = synchronized(guard) { (released == started).also { if (it) pass = now to made } }
    if (!handed) {
      // Casting ended while it was made.
      revoke(now, made.id)
      throw AppException(AppError.Gone)
    }
    made
  }

  /** Takes back every pass of this account that an ended process, or a server that did not answer, left behind. */
  suspend fun tidy(now: Session) = lock.withLock { sweep(now) }

  private suspend fun sweep(now: Session) {
    for (left in kept.read(now.account)) if (!delete(now.account, left)) return
  }

  /** The pass is no one's from now on; it is taken back before this returns, or asked for again until it is. */
  override suspend fun release() {
    val (owner, made) = synchronized(guard) {
      released++
      pass.also { pass = null }
    } ?: return
    revoke(owner, made.id)
  }

  /**
   * Once now; if the server does not take it, again and again while its account is signed in, waiting longer each time. A
   * process that ends meanwhile leaves it in [kept] for [tidy].
   */
  private suspend fun revoke(owner: Session, id: RemoteId) {
    if (delete(owner.account, id)) return
    retry.launch {
      var wait = retryMs
      while (session()?.account == owner.account) {
        delay(wait)
        if (delete(owner.account, id)) return@launch
        wait = (wait * 2).coerceAtMost(RETRY_MOST_MS)
      }
    }
  }

  /** With the session of [account] signed in now, whichever that is. */
  private suspend fun delete(account: AccountKey, id: RemoteId): Boolean {
    val now = session()?.takeIf { it.account == account } ?: return false
    return try {
      keys(now).delete(id)
      kept.remove(account, id)
      true
    } catch (e: CancellationException) {
      throw e
    } catch (_: AppException) {
      false
    }
  }

  companion object {
    private const val RETRY_MOST_MS = 5 * 60_000L

    /** The server's `/api`, from the address the app uses, with or without it. */
    fun apiBase(address: String) = address.trimEnd('/').removeSuffix("/api").plus("/api").toHttpUrlOrNull()

    /**
     * What the receiver is told it gets. A full-size photo is the original where a browser shows that, and the server's JPEG
     * otherwise; a video is the server's copy for playing. Flutter sends the original's type, also for a HEIC that arrives as JPEG.
     */
    fun contentTypeOf(photo: AssetDetails): String {
      val extension = photo.name.substringAfterLast('.', "").lowercase()
      return if (photo.kind == AssetKind.Video) {
        if (extension == "webm") "video/webm" else "video/mp4"
      } else {
        SHOWN[extension] ?: "image/jpeg"
      }
    }

    private val SHOWN = mapOf("jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "gif" to "image/gif", "webp" to "image/webp")
  }
}
