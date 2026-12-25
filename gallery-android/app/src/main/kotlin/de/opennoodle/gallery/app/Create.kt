package de.opennoodle.gallery.app

import android.content.Context
import android.graphics.Bitmap
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.media3.common.util.UnstableApi
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.Memory
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.image.ImageRequest
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.model.create.Collage
import de.opennoodle.gallery.core.model.create.CollageMaker
import de.opennoodle.gallery.core.model.create.CreatePhoto
import de.opennoodle.gallery.core.model.create.Film
import de.opennoodle.gallery.core.rest.create.DescribeServer
import de.opennoodle.gallery.feature.create.CollageOutcome
import de.opennoodle.gallery.feature.create.CollagePage
import de.opennoodle.gallery.feature.create.CreatePage
import de.opennoodle.gallery.feature.create.CreatePictureSize
import de.opennoodle.gallery.feature.create.CreatePorts
import de.opennoodle.gallery.feature.create.ExoFilmPlayer
import de.opennoodle.gallery.feature.create.FilmPage
import de.opennoodle.gallery.feature.create.createPhotoOf
import de.opennoodle.gallery.feature.memories.MemoryWords
import de.opennoodle.gallery.ui.design.strings.Strings
import de.opennoodle.gallery.ui.music.ExoRecapMusic
import kotlinx.coroutines.CoroutineScope

/** What Create needs of the app. A collage is of the account that was signed in when its page opened. */
class AppCreatePorts(
  private val app: Context, private val core: AppCore, override val scope: CoroutineScope, private val collages: CollageUploads, private val strings: () -> Strings,
) : CreatePorts {
  private val session = core.session
  private val videos = SessionClips(app, core)
  override val memories get() = core.collections.memories
  override val films get() = core.films

  override fun title(memory: Memory): String = MemoryWords(strings()).title(memory)

  override suspend fun describe(text: String, language: String?) =
    DescribeServer(core.connection.transport(session ?: throw AppException(AppError.Unauthorized))).describe(text, language)

  override suspend fun picture(photo: CreatePhoto, size: CreatePictureSize): Bitmap {
    val subject = ImageSubject.Photo(AssetRef(RowKey(photo.id.high, photo.id.low), photo.id), version = 0, thumbHash = photo.thumbHash)
    val request = when (size) {
      CreatePictureSize.Small -> ImageRequest(subject, ImagePurpose.Cell, 240)
      CreatePictureSize.Page -> ImageRequest(subject, ImagePurpose.Preview, 1080)
      is CreatePictureSize.Saved -> ImageRequest(subject, ImagePurpose.Original, size.side)
    }
    return core.images.loader.load(request).picture
  }

  override suspend fun save(jpeg: ByteArray, name: String): CollageOutcome {
    if (session == null || core.session != session) throw AppException(AppError.Unauthorized)
    return collages.save(jpeg, name)
  }

  @OptIn(UnstableApi::class)
  override fun video(photo: CreatePhoto) =
    if (session == null || core.session != session) null else videos.onServer(photo.id)?.let { ExoFilmPlayer(app, it) }

  override fun music() = ExoRecapMusic(app, "film-music")
}

/** The way to the collage maker from a selection: null with fewer photos than a collage has. */
fun collageOf(photos: List<AssetDetails>): Route.Collage? =
  photos.mapNotNull { createPhotoOf(it) }.takeIf { it.size >= Collage.MIN_PHOTOS }?.let { Route.Collage(it.take(CollageMaker.MAX_CANDIDATES), count = Collage.MAX_PHOTOS) }

/** The way to the film maker, the same way, with videos where the server [takesVideos]. */
fun filmOf(photos: List<AssetDetails>, takesVideos: Boolean): Route.Film? =
  photos.mapNotNull { createPhotoOf(it, takesVideos) }.takeIf { it.size >= Film.MIN_PHOTOS }?.let { Route.Film(it.take(Film.MAX_PHOTOS)) }

/** Somebody else may have the phone: then nothing is made. */
@Composable
fun CreateDestination(route: Route, core: AppCore, settings: AppSettings, model: MainViewModel, leave: () -> Unit) {
  if (settings.readOnly) return LaunchedEffect(route) { leave() }
  val ports = remember(core) { core.createPorts() }
  val open: (Route) -> Unit = { to -> model.navigate { it.push(to) } }
  if (route is Route.Collage) return CollagePage(ports, route, leave)
  if (route is Route.Film) return FilmPage(ports, route, open, leave)
  CreatePage(
    ports, open, { model.navigate { it.copy(tab = Tab.Photos, search = null, pages = emptyList()) } }, leave,
  )
}
