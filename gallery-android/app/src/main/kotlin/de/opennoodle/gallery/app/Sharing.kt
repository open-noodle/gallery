package de.opennoodle.gallery.app

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.app.platform.UserPictures
import de.opennoodle.gallery.core.api.CollectionContext
import de.opennoodle.gallery.core.api.SelectionFiles
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.image.ImageError
import de.opennoodle.gallery.core.image.ImageLoader
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.image.ImageRequest
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.LinkSource
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.rest.links.LinkDraft
import de.opennoodle.gallery.core.rest.links.SharedLink
import de.opennoodle.gallery.feature.sharing.SharingPictures
import de.opennoodle.gallery.feature.sharing.activity.ActivityHooks
import de.opennoodle.gallery.feature.sharing.activity.ActivityScreen
import de.opennoodle.gallery.feature.sharing.links.EditLinkScreen
import de.opennoodle.gallery.feature.sharing.links.LinkOutlet
import de.opennoodle.gallery.feature.sharing.links.NewLinkScreen
import de.opennoodle.gallery.feature.sharing.links.SharedLinksScreen
import de.opennoodle.gallery.feature.sharing.partners.PartnerScreen
import de.opennoodle.gallery.feature.sharing.partners.PartnersScreen
import de.opennoodle.gallery.feature.sharing.partners.PlainTimeline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** What of a link's photos is kept for its page: many lie in a file, the rest in what the system saves. */
class LinkPhotos(private val files: SelectionFiles) {
  suspend fun routeOf(draft: LinkDraft): Route.NewLink {
    val album = draft.album
    if (album != null) return Route.NewLink(LinkSource.Album(album, draft.space))
    if (draft.assets.size <= MANY) return Route.NewLink(LinkSource.Photos(draft.assets, draft.space, draft.contributed))
    val name = files.newName()
    files.write(name, draft.assets.map { RowKey(it.high, it.low) })
    return Route.NewLink(LinkSource.Photos(emptyList(), draft.space, draft.contributed, name))
  }

  /** Null for photos that cannot be read again. */
  suspend fun draftOf(source: LinkSource): LinkDraft? = when (source) {
    is LinkSource.Album -> LinkDraft(emptyList(), source.album, source.space)
    is LinkSource.Photos -> {
      val kept = source.file?.let { files.read(it) ?: return null }?.map { RemoteId(it.high, it.low) }
      LinkDraft(kept ?: source.assets, null, source.space, source.contributed)
    }
  }

  /** Those of pages that will not come back. */
  suspend fun keepOnly(navigation: Navigation) =
    files.keepOnly(navigation.pages.mapNotNullTo(HashSet()) { (((it.route as? Route.NewLink)?.of) as? LinkSource.Photos)?.file })

  private companion object {
    const val MANY = 200
  }
}

/** Pictures of the sharing pages. The last few people are kept: they come again in every row. */
class AppSharingPictures(
  private val loader: ImageLoader<android.graphics.Bitmap>,
  private val users: UserPictures,
  /** While the locked folder is open, the server hands its photos to whoever asks in this session. */
  private val isLocked: suspend (RemoteId) -> Boolean,
) : SharingPictures {
  private val people = LruCache<Pair<RemoteId, Long>, ImageBitmap>(PEOPLE)

  override suspend fun photo(asset: RemoteId, side: Int): ImageBitmap? = load(asset, side, ImagePurpose.Cell)

  suspend fun cover(asset: RemoteId, side: Int): ImageBitmap? = load(asset, side, ImagePurpose.Whole)

  private suspend fun load(asset: RemoteId, side: Int, purpose: ImagePurpose): ImageBitmap? = try {
    if (isLocked(asset)) return null
    // Named by its id alone: it may not be among the photos that were synced.
    val photo = ImageSubject.Photo(AssetRef(RowKey(asset.high, asset.low), asset), version = 0)
    loader.load(ImageRequest(photo, purpose, side)).picture.asImageBitmap()
  } catch (_: ImageError) {
    null
  }

  override suspend fun avatar(user: RemoteId, version: Long): ImageBitmap? = people.get(user to version) ?: withContext(Dispatchers.Default) {
    users.of(user, version)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.asImageBitmap()?.also { people.put(user to version, it) }
  }

  private companion object {
    const val PEOPLE = 64
  }
}

private class AppLinkOutlet(private val core: AppCore, private val activity: Activity) : LinkOutlet {
  override fun addressOf(link: SharedLink): String? {
    val server = core.connection.link.value?.address ?: return null
    return link.address(server, core.facts.state.value.config?.externalDomain)
  }

  override fun copy(address: String) {
    (activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(null, address))
  }

  override fun share(address: String) {
    try {
      activity.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, address), null))
    } catch (_: ActivityNotFoundException) {
    }
  }
}

/** Shared links, partners and an album's activity. */
@Composable
fun SharingDestination(route: Route, core: AppCore, model: MainViewModel, activity: Activity, leave: () -> Unit) {
  // Until it is known who may what, nothing is said: a page would go because nobody may do anything.
  val known by core.collectionContext.collectAsStateWithLifecycle(null as CollectionContext?)
  val context = known ?: return
  val outlet = remember(core, activity) { AppLinkOutlet(core, activity) }
  val pictures = core.sharingPictures
  fun open(to: Route) = model.navigate { it.push(to) }
  when (route) {
    Route.SharedLinks -> SharedLinksScreen(core.links, context, outlet, pictures, { open(Route.SharedLink(it)) }, leave, search = core.listSearch)
    is Route.SharedLink -> EditLinkScreen(route.id, core.links, context, outlet, leave)
    is Route.NewLink -> {
      val draft by produceState<LinkDraft?>(null, route) { value = core.linkPhotos.draftOf(route.of) ?: run { leave(); null } }
      NewLinkScreen(draft, core.links, context, outlet, { core.facts.refresh() }, leave)
    }
    Route.Partners -> PartnersScreen(core.collections, context, pictures, { open(Route.Partner(it)) }, leave, search = core.listSearch)
    is Route.Partner -> {
      val photo = { ref: AssetRef -> ref.remote?.let { open(Route.Asset(it)) } ?: Unit }
      val host = remember(pictures) { PlainTimeline(pictures, photo.takeIf { Registry.canOpen(ANY_PHOTO) }) }
      PartnerScreen(route.user, core.collections, core.timelines, context, host, leave)
    }
    is Route.AlbumActivity -> {
      val whole by remember(core) { core.sync.status.map { it.completedAt != null }.distinctUntilChanged() }.collectAsStateWithLifecycle(false)
      val hooks = remember(core, whole) {
        ActivityHooks(core::nameOf, { id: RemoteId -> open(Route.Asset(id, route.album)) }.takeIf { Registry.canOpen(ANY_PHOTO) }, whole)
      }
      ActivityScreen(route.album, route.asset, core.collections, core.activities, context, pictures, hooks, leave)
    }
    else -> Unit
  }
}

private suspend fun AppCore.nameOf(asset: RemoteId): String? {
  val row = timelines.rowOf(asset) ?: return null
  return timelines.open(TimelineScope.RemoteAssets(listOf(asset)))?.use { it.details(listOf(row)).firstOrNull()?.name }
}

private val ANY_PHOTO = Route.Asset(RemoteId(0, 0))
