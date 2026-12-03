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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File

/** The id of a pass that was made and not yet taken back, per account, so that one left by an ended process is taken back later. */
interface KeptPasses {
  fun read(account: AccountKey): RemoteId?
  fun write(account: AccountKey, id: RemoteId?)
}

/** One small file per account. */
class PassFiles(private val folder: File) : KeptPasses {
  override fun read(account: AccountKey): RemoteId? = runCatching { RemoteId.parse(folder.resolve(account.local).readText().trim()) }.getOrNull()

  override fun write(account: AccountKey, id: RemoteId?) {
    val file = folder.resolve(account.local)
    if (id == null) {
      file.delete()
    } else {
      folder.mkdirs()
      file.writeText("$id")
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
  private val name: String = "Gallery Cast",
) : CastMedia {
  private val lock = Mutex()
  private var pass: Pair<Session, CastPass>? = null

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
    pass?.takeIf { it.first == now }?.let { return it.second }
    // One of an account that is no longer signed in cannot be taken back with this session.
    pass = null
    sweep(now)
    val made = keys(now).create(name)
    kept.write(now.account, made.id)
    pass = now to made
    made
  }

  /** Takes back a pass that an ended process left behind, once its account is signed in. */
  suspend fun tidy(now: Session) = lock.withLock { sweep(now) }

  private suspend fun sweep(now: Session) {
    val left = kept.read(now.account) ?: return
    try {
      keys(now).delete(left)
      kept.write(now.account, null)
    } catch (e: CancellationException) {
      throw e
    } catch (_: AppException) {
      // Offline: next time.
    }
  }

  override suspend fun release() {
    lock.withLock {
      val (owner, made) = pass ?: return
      pass = null
      try {
        keys(owner).delete(made.id)
        kept.write(owner.account, null)
      } catch (e: CancellationException) {
        throw e
      } catch (_: AppException) {
        // Kept, and taken back by the next sweep.
      }
    }
  }

  companion object {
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
