package de.opennoodle.gallery.app

import android.content.Context
import android.graphics.Bitmap
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.Memory
import de.opennoodle.gallery.core.api.PeopleOrigin
import de.opennoodle.gallery.core.api.PeopleQuery
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.image.ImageRequest
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.model.create.Collage
import de.opennoodle.gallery.core.model.create.CollageMaker
import de.opennoodle.gallery.core.model.create.CreatePhoto
import de.opennoodle.gallery.core.model.create.CreationPhoto
import de.opennoodle.gallery.core.model.create.Creations
import de.opennoodle.gallery.core.model.create.Film
import de.opennoodle.gallery.core.rest.create.CreationServer
import de.opennoodle.gallery.core.rest.create.DescribeServer
import de.opennoodle.gallery.feature.create.CollageOutcome
import de.opennoodle.gallery.feature.create.CollagePage
import de.opennoodle.gallery.feature.create.CreateIcons
import de.opennoodle.gallery.feature.create.CreatePage
import de.opennoodle.gallery.feature.create.CreatePictureSize
import de.opennoodle.gallery.feature.create.CreatePorts
import de.opennoodle.gallery.feature.create.CreationPorts
import de.opennoodle.gallery.feature.create.CreationsPage
import de.opennoodle.gallery.feature.create.ExoFilmPlayer
import de.opennoodle.gallery.feature.create.FilmPage
import de.opennoodle.gallery.feature.create.RulesPage
import de.opennoodle.gallery.feature.create.SavedCreations
import de.opennoodle.gallery.feature.create.createPhotoOf
import de.opennoodle.gallery.feature.create.reasonOf
import de.opennoodle.gallery.feature.create.titleOf
import de.opennoodle.gallery.feature.memories.MemoryExtra
import de.opennoodle.gallery.feature.memories.MemoryExtras
import de.opennoodle.gallery.feature.memories.MemoryWords
import de.opennoodle.gallery.feature.people.Face as PersonFace
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.Strings
import de.opennoodle.gallery.ui.music.ExoRecapMusic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first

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

  override suspend fun picture(photo: CreatePhoto, size: CreatePictureSize): Bitmap = core.pictureToCreate(photo.id, photo.thumbHash, size)

  override suspend fun save(jpeg: ByteArray, name: String): CollageOutcome {
    if (session == null || core.session != session) throw AppException(AppError.Unauthorized)
    return collages.save(jpeg, name)
  }

  @OptIn(UnstableApi::class)
  override fun video(photo: CreatePhoto) =
    if (session == null || core.session != session) null else videos.onServer(photo.id)?.let { ExoFilmPlayer(app, it) }

  override fun filmed(suggestion: RemoteId) {
    if (session != null && core.session == session) core.creations.value?.filmed(suggestion)
  }

  override fun music() = ExoRecapMusic(app, "film-music")
}

private suspend fun AppCore.pictureToCreate(id: RemoteId, thumbHash: String?, size: CreatePictureSize): Bitmap {
  val subject = ImageSubject.Photo(AssetRef(RowKey(id.high, id.low), id), version = 0, thumbHash = thumbHash)
  val request = when (size) {
    CreatePictureSize.Small -> ImageRequest(subject, ImagePurpose.Cell, 240)
    CreatePictureSize.Page -> ImageRequest(subject, ImagePurpose.Preview, 1080)
    is CreatePictureSize.Saved -> ImageRequest(subject, ImagePurpose.Original, size.side)
  }
  return images.loader.load(request).picture
}

/** What the creations of the [session] need of the app. What still runs when it ends does nothing in the next one. */
class AppCreationPorts(
  private val core: AppCore,
  override val scope: CoroutineScope,
  private val session: Session,
  private val collages: CollageUploads,
  override val saved: SavedCreations,
) : CreationPorts {
  private val server = CreationServer(core.connection.transport(session))
  override val creations: Creations get() = server
  override val hasMemories get() = core.collections.memories.isOn

  override suspend fun picture(photo: CreationPhoto, size: CreatePictureSize): Bitmap {
    checkSession()
    return core.pictureToCreate(photo.id, photo.thumbHash, size)
  }

  override suspend fun save(file: ByteArray, name: String): CollageOutcome {
    checkSession()
    return collages.save(file, name)
  }

  override suspend fun stack(original: RemoteId, copy: RemoteId) {
    server.stack(original, copy)
    core.sync.request()
  }

  override suspend fun people(): List<Person> {
    checkSession()
    val list = core.collections.people.list(PeopleQuery()).first { it.origin == PeopleOrigin.Server || it.error != null }
    // Those synced to this phone are not all of them.
    if (list.origin != PeopleOrigin.Server) throw AppException(list.error ?: AppError.Unreachable)
    return list.people.filter { it.ref.space == null }
  }

  @Composable
  override fun Face(person: Person, size: Dp) = PersonFace(person, size, core.faces)

  private fun checkSession() {
    if (core.session != session) throw AppException(AppError.Unauthorized)
  }
}

/** The suggestions in the row of memories: none for somebody else who has the phone, nor for a user who wants no memories. */
class AppMemoryExtras(private val core: AppCore, private val show: (Route) -> Unit) : MemoryExtras {
  @Composable
  override fun cards(): List<MemoryExtra> {
    val settings by core.appSettings.state.collectAsStateWithLifecycle()
    val isOn by core.collections.memories.isOn.collectAsStateWithLifecycle(false)
    val creations by core.creations.collectAsStateWithLifecycle()
    if (settings.readOnly || !isOn) return emptyList()
    val words = LocalStrings.current
    return creations?.waiting.orEmpty().map { (creation, picture) ->
      val title = words.titleOf(creation.picture)
      MemoryExtra(creation.id, title, "$title, ${words.reasonOf(creation)}", picture, CreateIcons.Wand)
    }
  }

  override fun open(id: RemoteId) = show(Route.Creations(id))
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
  val open = { to: Route -> model.navigate { it.push(to) } }
  val creations by core.creations.collectAsStateWithLifecycle()
  if (route is Route.Creations || route == Route.CreationRules) {
    val suggested = creations ?: return LaunchedEffect(route) { leave() }
    if (route is Route.Creations) CreationsPage(suggested, route.focus, open, leave)
    else RulesPage(suggested.ports, leave)
    return
  }
  val ports = remember(core) { core.createPorts() }
  val open: (Route) -> Unit = { to -> model.navigate { it.push(to) } }
  if (route is Route.Collage) return CollagePage(ports, route, leave)
  if (route is Route.Film) return FilmPage(ports, route, open, leave)
  CreatePage(
    ports, open, { model.navigate { it.copy(tab = Tab.Photos, search = null, pages = emptyList()) } }, leave, creations,
  )
}
