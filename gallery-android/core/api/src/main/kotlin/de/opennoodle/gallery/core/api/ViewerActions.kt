package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.RemoteId

/**
 * The menu of the viewer, in its order (`action_button.utils.dart`); [SetSpaceCover] and [SetPersonPicture] are Gallery's own. [AddTo] is the picker of albums
 * and spaces under Add (`add_action_button.widget.dart`), never in the menu.
 */
enum class ViewerAction {
  OpenInfo, LikeActivity, Share, ShareLink, Cast, SetAlbumCover, SetSpaceCover, SetPersonPicture, SimilarPhotos, SetProfilePicture, ViewInTimeline, Slideshow, Download,
  Upload, OpenInBrowser, Unstack, Archive, Unarchive, MoveToLockedFolder, RemoveFromLockedFolder, RemoveFromAlbum, RestoreFromTrash,
  RemoveDeviceCopy, Delete, Troubleshoot, AddTo;

  /** Some have a button of their own in the bar, or are under Add. */
  val isInMenu: Boolean get() = this !in IN_BAR

  private companion object {
    val IN_BAR = setOf(Share, MoveToLockedFolder, Upload, Delete, Archive, Unarchive, RestoreFromTrash, AddTo)
  }
}

/** Where the viewer was opened from, as far as it decides anything. */
enum class ViewerOrigin { Main, DeepLink, Trash, Locked, Archive, DeviceAlbum, Favorites, Other }

/** The album the photo is seen in. [isOwner]: its cover is the viewer's to choose. */
class ViewedAlbum(val hasActivity: Boolean, val isShared: Boolean, val isOwner: Boolean = true)

/** The space the photo is seen in. [mayCover]: the viewer is one of its owners or editors, on a server with spaces. */
class ViewedSpace(val mayCover: Boolean)

/** The person whose page the photo is seen from. [mayChoose]: their picture is the viewer's to choose. */
class ViewedPerson(val mayChoose: Boolean)

class ViewerContext(
  val asset: AssetFacts,
  val viewer: RemoteId?,
  val origin: ViewerOrigin = ViewerOrigin.Main,
  val album: ViewedAlbum? = null,
  val space: ViewedSpace? = null,
  val isCasting: Boolean = false,
  val troubleshooting: Boolean = false,
  val isOnline: Boolean = true,
  val readOnly: Boolean = false,
  val deviceDeletion: Boolean = false,
  /** More than one photo is selected behind the viewer. */
  val isOfSelection: Boolean = false,
  val isInLockedFolder: Boolean = origin == ViewerOrigin.Locked,
  val isArchived: Boolean = asset.isArchived,
  val isStacked: Boolean = asset.stack != null,
  val isOwner: Boolean = asset.owner != null && asset.owner == viewer,
  val person: ViewedPerson? = null,
)

fun isShown(action: ViewerAction, context: ViewerContext): Boolean {
  if (context.readOnly && action !in HARMLESS) return false
  val asset = context.asset
  val hasRemote = asset.ref.remote != null
  val open = !context.isInLockedFolder
  return when (action) {
    ViewerAction.OpenInfo, ViewerAction.Share, ViewerAction.Slideshow, ViewerAction.Delete -> true
    ViewerAction.Troubleshoot -> context.troubleshooting
    ViewerAction.LikeActivity -> open && context.album?.let { it.hasActivity && it.isShared } ?: false
    ViewerAction.ShareLink, ViewerAction.OpenInBrowser -> open && hasRemote
    ViewerAction.Cast -> context.isCasting || hasRemote
    ViewerAction.SetAlbumCover -> open && context.album?.isOwner == true && !context.isOfSelection
    ViewerAction.SetSpaceCover -> open && hasRemote && context.space?.mayCover == true && !context.isOfSelection
    // A link opens its photo over any page, and that photo need not show the page's person.
    ViewerAction.SetPersonPicture ->
      open && hasRemote && context.person?.mayChoose == true && !context.isOfSelection && context.origin != ViewerOrigin.DeepLink
    ViewerAction.SimilarPhotos -> open && asset.isServerPhoto
    ViewerAction.SetProfilePicture -> open && asset.isServerPhoto && context.isOwner
    ViewerAction.ViewInTimeline -> context.isOwner && context.origin !in NOT_IN_TIMELINE
    ViewerAction.Download -> open && hasRemote && asset.ref.device == null
    ViewerAction.Upload -> open && !hasRemote
    // Anybody's photo on the server goes into an album; the picker says which spaces take it.
    ViewerAction.AddTo -> open && hasRemote && context.origin != ViewerOrigin.Trash
    ViewerAction.Unstack -> context.isOwner && open && context.isStacked && context.origin != ViewerOrigin.Trash
    ViewerAction.Archive -> context.isOwner && open && hasRemote && !context.isArchived
    ViewerAction.Unarchive -> context.isOwner && open && hasRemote && context.isArchived
    ViewerAction.MoveToLockedFolder -> context.isOwner && open && hasRemote
    ViewerAction.RemoveFromLockedFolder -> context.isOwner && !open && hasRemote
    ViewerAction.RemoveFromAlbum -> context.isOwner && open && context.album != null
    ViewerAction.RestoreFromTrash -> context.isOwner && open && hasRemote && context.origin == ViewerOrigin.Trash
    ViewerAction.RemoveDeviceCopy -> open && asset.ref.isMerged && context.deviceDeletion
  }
}

/** The menu's entries, and whether the server being away disables each. */
fun viewerMenu(context: ViewerContext): List<Pair<ViewerAction, DisabledReason?>> = ViewerAction.entries
  .filter { it.isInMenu && isShown(it, context) }
  .map { it to if (!context.isOnline && it !in WITHOUT_SERVER) DisabledReason.Offline else null }

enum class ViewerButton { Restore, Share, Upload, Edit, Add, Delete }

/** The bar under the photo. [mayEdit] says whether this kind of photo has an editor, on this server or on this phone. */
fun viewerBar(context: ViewerContext, mayEdit: Boolean): List<ViewerButton> = if (context.readOnly) emptyList() else buildList {
  val asset = context.asset
  if (context.isOwner && asset.isTrashed) add(ViewerButton.Restore)
  add(ViewerButton.Share)
  if (context.isInLockedFolder) return@buildList
  if (context.origin != ViewerOrigin.Trash) {
    if (!asset.isServerPhoto && asset.ref.remote == null) add(ViewerButton.Upload)
    // A file of this phone is edited as another photo, whoever's the server's is.
    if (mayEdit && (context.isOwner || asset.ref.device != null)) add(ViewerButton.Edit)
    if (asset.ref.remote != null) add(ViewerButton.Add)
  }
  if (context.isOwner || context.deviceDeletion && asset.ref.device != null) add(ViewerButton.Delete)
}

private val HARMLESS = setOf(ViewerAction.OpenInfo, ViewerAction.Cast, ViewerAction.ViewInTimeline, ViewerAction.Slideshow)
private val NOT_IN_TIMELINE = setOf(
  ViewerOrigin.Main, ViewerOrigin.Trash, ViewerOrigin.Locked, ViewerOrigin.Archive, ViewerOrigin.DeviceAlbum,
)
private val WITHOUT_SERVER = setOf(
  ViewerAction.OpenInfo, ViewerAction.ViewInTimeline, ViewerAction.Slideshow, ViewerAction.Troubleshoot,
)

/** The photo on the server's web pages. [server] is its address without `/api`. */
fun webAddressOf(server: String, asset: RemoteId, origin: ViewerOrigin): String {
  val page = when (origin) {
    ViewerOrigin.Favorites -> "/favorites"
    ViewerOrigin.Trash -> "/trash"
    ViewerOrigin.Archive -> "/archive"
    else -> ""
  }
  return "${server.trimEnd('/').removeSuffix("/api")}$page/photos/$asset"
}
