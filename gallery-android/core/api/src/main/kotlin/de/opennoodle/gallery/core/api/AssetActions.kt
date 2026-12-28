package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.core.model.create.Collage
import de.opennoodle.gallery.core.model.create.Film

/** Where photos are selected. What it offers is the action matrix. */
sealed interface Surface {
  /** The Photos tab, and every page that shows photos like it. */
  data class Photos(val origin: Origin = Origin.Main) : Surface

  data object Favorites : Surface
  data object Archive : Surface
  data class Album(val isOwner: Boolean) : Surface
  data class Space(val role: SpaceRole?) : Surface
  data class SpaceAlbum(val role: SpaceRole?) : Surface
  data object Partner : Surface
  data object DeviceAlbum : Surface
  data object Trash : Surface
  data object Locked : Surface

  enum class Origin { Main, Person, Place, Map, Search, Other }

  companion object {
    /** [isAlbumOwner] and [role] are of the album or space shown; unknown grants nothing. */
    fun of(scope: TimelineScope, isAlbumOwner: Boolean = false, role: SpaceRole? = null): Surface = when (scope) {
      is TimelineScope.Main -> Photos()
      TimelineScope.Favorites -> Favorites
      TimelineScope.Archive -> Archive
      TimelineScope.Trash -> Trash
      TimelineScope.Locked -> Locked
      is TimelineScope.Album -> Album(isAlbumOwner)
      is TimelineScope.Space -> Space(role)
      is TimelineScope.SpaceAlbum -> SpaceAlbum(role)
      is TimelineScope.Partner -> Partner
      is TimelineScope.DeviceAlbum -> DeviceAlbum
      is TimelineScope.Person -> Photos(Origin.Person)
      is TimelineScope.Place -> Photos(Origin.Place)
      is TimelineScope.Map -> Photos(Origin.Map)
      is TimelineScope.Other -> Photos(if (scope.kind == "search") Origin.Search else Origin.Other)
      TimelineScope.Videos, TimelineScope.RecentlyAdded, TimelineScope.RecentlyTaken, is TimelineScope.RemoteAssets -> Photos(Origin.Other)
    }
  }
}

enum class AssetAction {
  Troubleshoot, Share, ShareLink, Download, Delete, Favorite, Archive, RemoveFromSpaces, Tag, EditDateTime, EditLocation, Lock, Stack,
  RemoveDeviceCopy, Upload, RemoveFromSpace, RemoveFromAlbum, SetAlbumCover, Restore,

  /** A quarter or half turn of the photos, keeping their other edits (Gallery's, as on the web; the Flutter app has none). */
  Rotate,

  /** The picker of albums and spaces. */
  AddTo,

  /** What is chosen, one photo after another in the album's order: the album page's own. The Flutter app has none. */
  Slideshow,

  /** The collage maker, with these photos (the web's; the Flutter app has none). */
  CreateCollage,

  /** The film maker, the same way. */
  CreateFilm,
}

/** What an action does to this selection: names its label, and what is asked before it. */
enum class ActionVerb {
  Troubleshoot, Share, ShareLink, Download, Trash, DeleteForever, DeleteFromDevice, Favorite, Unfavorite, Archive, Unarchive,
  RemoveFromSpaces, Tag, EditDateTime, EditLocation, Lock, Unlock, Stack, Unstack, RemoveDeviceCopy, Upload, RemoveFromSpace,
  RemoveFromAlbum, SetAlbumCover, Restore, AddTo, AddToAlbum, Rotate, Slideshow, CreateCollage, CreateFilm,
}

enum class DisabledReason {
  /** It needs the server, which cannot be reached. Nothing is kept for later: offline edits could conflict. */
  Offline,

  /** Nothing of the selection is on the server. */
  NothingOnServer,

  /** Its owner does not want it. */
  TurnedOff,
}

sealed interface Eligibility {
  data object Hidden : Eligibility

  data class Disabled(val verb: ActionVerb, val reason: DisabledReason) : Eligibility

  /** [targets] is the part of the selection it acts on, in its order. */
  class Enabled(val verb: ActionVerb, val targets: List<AssetFacts>) : Eligibility
}

/** What decides which actions a photo takes. */
class AssetFacts(
  val ref: AssetRef,
  /** Null for a file of this phone, also where the server has the same: a device album shows files. */
  val owner: RemoteId?,
  val kind: AssetKind = AssetKind.Image,
  val visibility: AssetVisibility? = null,
  val isTrashed: Boolean = false,
  val isFavorite: Boolean = false,
  val stack: RemoteId? = null,
  /** A still the server edits: not a live photo, a moving one, a GIF, an SVG or a panorama it knows by its name. */
  val isEditableStill: Boolean = false,
) {
  val isServerPhoto: Boolean get() = owner != null
  val isArchived: Boolean get() = visibility == AssetVisibility.Archive
  val isLocked: Boolean get() = visibility == AssetVisibility.Locked

  internal fun isSame(other: AssetFacts) = ref == other.ref && ref.remote == other.ref.remote && ref.device == other.ref.device &&
    owner == other.owner && kind == other.kind && visibility == other.visibility && isTrashed == other.isTrashed &&
    isFavorite == other.isFavorite && stack == other.stack && isEditableStill == other.isEditableStill
}

fun AssetDetails.facts() = AssetFacts(ref, owner, kind, visibility, deletedAt != null, isFavorite, stack, isEditableStill)

/** What the server's editor takes (`AssetService.editAsset`), as far as this phone can tell: an image that does not move. */
val AssetDetails.isEditableStill: Boolean
  get() = kind == AssetKind.Image && !isMotion && !isAnimated && motionVideo == null && name.substringAfterLast('.', "").lowercase() !in NOT_EDITABLE

private val NOT_EDITABLE = setOf("gif", "svg", "insp")

/**
 * Everything but the selection that actions depend on. What is not known is absent: no capability, no role, no preference,
 * and so no action that needs it.
 */
class ActionContext(
  val viewer: RemoteId?,
  val capabilities: Capabilities = Capabilities.Unknown,
  val policy: Policy = Policy.Denied,
  val preferences: UserPreferences? = null,
  val isOnline: Boolean = true,
  val troubleshooting: Boolean = false,
  /** How many of the viewer's spaces the selection can be removed from. */
  val removableSpaces: Int = 0,
  /** No device file is deleted before the backup was proven. */
  val deviceDeletion: Boolean = false,
  /** The server makes films. */
  val films: Boolean = false,
)

/** In the order of the bar. */
fun actionsOf(surface: Surface): List<AssetAction> = when (surface) {
  is Surface.Photos -> PHOTOS
  Surface.Favorites -> FAVORITES
  Surface.Archive -> ARCHIVE
  is Surface.Album -> if (surface.isOwner) OWN_ALBUM else OTHERS_ALBUM
  is Surface.Space -> SPACE
  is Surface.SpaceAlbum -> SPACE_ALBUM
  Surface.Partner -> PARTNER
  Surface.DeviceAlbum -> DEVICE_ALBUM
  Surface.Trash -> TRASH
  Surface.Locked -> LOCKED
}

/** What [surface] shows for [selection], disabled ones too. */
fun offeredActions(selection: List<AssetFacts>, surface: Surface, context: ActionContext): List<Pair<AssetAction, Eligibility>> =
  actionsOf(surface).map { it to eligibility(it, selection, surface, context) }.filter { it.second != Eligibility.Hidden }

/** The whole rule: what [action] does to [selection] here, if anything. */
fun eligibility(action: AssetAction, selection: List<AssetFacts>, surface: Surface, context: ActionContext): Eligibility {
  if (context.policy.readOnly || action !in actionsOf(surface)) return Eligibility.Hidden
  val rule = Rule(selection, surface, context)
  val found = rule.of(action)
  if (found is Eligibility.Enabled && !context.isOnline && rule.needsServer(found)) {
    return Eligibility.Disabled(found.verb, DisabledReason.Offline)
  }
  return found
}

private class Rule(private val selection: List<AssetFacts>, private val surface: Surface, private val context: ActionContext) {
  private val onServer = selection.filter { it.isServerPhoto }
  private val owned = onServer.filter { it.owner == context.viewer }

  fun of(action: AssetAction): Eligibility = when (action) {
    AssetAction.Troubleshoot -> offer(ActionVerb.Troubleshoot, selection.takeIf { context.troubleshooting && it.size == 1 })
    AssetAction.Share -> offer(ActionVerb.Share, selection)
    // In a space a link covers what the space shows, also others' photos, so the server asks for a role.
    AssetAction.ShareLink -> offer(ActionVerb.ShareLink, onServer.takeIf { surface !is Surface.Space || surface.role.mayEdit })
    AssetAction.Download -> offer(ActionVerb.Download, onServer)
    AssetAction.Delete -> delete()
    AssetAction.Favorite -> favorite()
    AssetAction.Archive -> archive()
    AssetAction.RemoveFromSpaces -> offer(
      ActionVerb.RemoveFromSpaces, onServer.takeIf { (surface as? Surface.Photos)?.origin == Surface.Origin.Main && context.removableSpaces > 0 },
    )
    AssetAction.Tag -> offer(ActionVerb.Tag, owned.takeIf { context.preferences?.tags == true })
    AssetAction.EditDateTime -> offer(ActionVerb.EditDateTime, owned)
    AssetAction.EditLocation -> offer(ActionVerb.EditLocation, owned)
    AssetAction.Rotate -> offer(
      ActionVerb.Rotate, owned.filter { it.isEditableStill && !it.isTrashed && !it.isLocked }.takeIf { Capability.AssetEdits in context.capabilities },
    )
    AssetAction.Lock -> owned.filter { !it.isLocked }.let { if (it.isNotEmpty()) offer(ActionVerb.Lock, it) else offer(ActionVerb.Unlock, owned) }
    AssetAction.Stack -> stack()
    AssetAction.RemoveDeviceCopy -> offer(ActionVerb.RemoveDeviceCopy, selection.filter { it.ref.isMerged }.takeIf { context.deviceDeletion })
    AssetAction.Upload -> offer(ActionVerb.Upload, selection.filter { !it.isServerPhoto && it.ref.remote == null })
    AssetAction.RemoveFromSpace -> offer(ActionVerb.RemoveFromSpace, onServer.takeIf { (surface as? Surface.Space)?.role.mayEdit })
    AssetAction.RemoveFromAlbum -> removeFromAlbum()
    AssetAction.SetAlbumCover -> offer(ActionVerb.SetAlbumCover, onServer.takeIf { it.size == 1 })
    AssetAction.Restore -> offer(ActionVerb.Restore, owned.filter { it.isTrashed })
    AssetAction.AddTo -> addTo()
    AssetAction.Slideshow -> offer(ActionVerb.Slideshow, onServer)
    // Anyone's that the viewer sees: it makes a photo of the viewer's own.
    AssetAction.CreateCollage -> offer(ActionVerb.CreateCollage, pictures().takeIf { it.size >= Collage.MIN_PHOTOS })
    AssetAction.CreateFilm -> offer(ActionVerb.CreateFilm, pictures().takeIf { context.films && it.size >= Film.MIN_PHOTOS })
  }

  /** What something new can be made of. */
  private fun pictures() = onServer.filter { it.ref.remote != null && it.kind == AssetKind.Image && !it.isTrashed && !it.isLocked }

  fun needsServer(enabled: Eligibility.Enabled): Boolean = when (enabled.verb) {
    ActionVerb.Troubleshoot -> false
    // It plays what this phone shows, as the album's bar does.
    ActionVerb.Slideshow -> false
    // Uploads are the only work that waits.
    ActionVerb.Upload -> false
    // The phone's own files can be shared without it.
    ActionVerb.Share -> enabled.targets.any { it.ref.device == null }
    else -> true
  }

  private fun offer(verb: ActionVerb, targets: List<AssetFacts>?): Eligibility =
    if (targets.isNullOrEmpty()) Eligibility.Hidden else Eligibility.Enabled(verb, targets)

  /**
   * Of the viewer's own photos, and of files on this phone. Photos in the trash or the locked folder go for good. What is in
   * the trash already stays as it is when others join it.
   */
  private fun delete(): Eligibility {
    val device = if (context.deviceDeletion) selection.filter { it.ref.device != null } else emptyList()
    if (owned.isEmpty()) return offer(ActionVerb.DeleteFromDevice, device)
    // Not knowing better, the trash: a server without one deletes from it.
    val trash = !context.capabilities.loaded || Capability.Trash in context.capabilities
    if (!trash || owned.all { it.isTrashed || it.isLocked }) return Eligibility.Enabled(ActionVerb.DeleteForever, owned)
    return Eligibility.Enabled(ActionVerb.Trash, owned.filter { !it.isTrashed })
  }

  /** Anyone's photos: a favorite is the viewer's, not the owner's (#763). A server without that takes it for own photos only. */
  private fun favorite(): Eligibility {
    val candidates = if (Capability.ViewerFavorites in context.capabilities) onServer else owned
    val others = candidates.filter { !it.isFavorite }
    return if (others.isNotEmpty()) offer(ActionVerb.Favorite, others) else offer(ActionVerb.Unfavorite, candidates)
  }

  /** Locked photos are in neither direction, and hold back the one out of the archive. */
  private fun archive(): Eligibility = if (owned.any { !it.isArchived }) {
    offer(ActionVerb.Archive, owned.filter { it.visibility == AssetVisibility.Timeline })
  } else {
    offer(ActionVerb.Unarchive, owned.filter { it.isArchived })
  }

  /** Stacking takes at least two photos; those in a stack already bring it along. */
  private fun stack(): Eligibility = if (owned.any { it.stack == null }) {
    offer(ActionVerb.Stack, owned.takeIf { it.size > 1 })
  } else {
    offer(ActionVerb.Unstack, owned)
  }

  private fun removeFromAlbum(): Eligibility = when (surface) {
    is Surface.SpaceAlbum -> when {
      !surface.role.mayEdit -> Eligibility.Hidden
      onServer.isEmpty() -> Eligibility.Disabled(ActionVerb.RemoveFromAlbum, DisabledReason.NothingOnServer)
      else -> offer(ActionVerb.RemoveFromAlbum, onServer)
    }
    else -> offer(ActionVerb.RemoveFromAlbum, onServer)
  }

  /** The picker is there with the bar, also while the selection is cleared under it. */
  private fun addTo(): Eligibility = when (surface) {
    Surface.Partner -> Eligibility.Enabled(ActionVerb.AddToAlbum, selection)
    Surface.Favorites -> if (selection.any { it.ref.remote != null }) Eligibility.Enabled(ActionVerb.AddTo, selection) else Eligibility.Hidden
    else -> Eligibility.Enabled(ActionVerb.AddTo, selection)
  }
}

private val SpaceRole?.mayEdit: Boolean get() = this == SpaceRole.Editor || this == SpaceRole.Owner

private val PHOTOS = listOf(
  AssetAction.Troubleshoot, AssetAction.Share, AssetAction.ShareLink, AssetAction.Download, AssetAction.Delete, AssetAction.Favorite,
  AssetAction.Archive, AssetAction.RemoveFromSpaces, AssetAction.Tag, AssetAction.EditDateTime, AssetAction.EditLocation, AssetAction.Rotate,
  AssetAction.CreateCollage, AssetAction.CreateFilm, AssetAction.Lock,
  AssetAction.Stack, AssetAction.RemoveDeviceCopy, AssetAction.Upload, AssetAction.AddTo,
)
private val FAVORITES = listOf(
  AssetAction.Troubleshoot, AssetAction.Share, AssetAction.ShareLink, AssetAction.Favorite, AssetAction.Archive, AssetAction.Download,
  AssetAction.Delete, AssetAction.EditDateTime, AssetAction.EditLocation, AssetAction.Rotate,
  AssetAction.CreateCollage, AssetAction.CreateFilm, AssetAction.Lock, AssetAction.Stack, AssetAction.RemoveDeviceCopy,
  AssetAction.AddTo,
)
private val ARCHIVE = listOf(
  AssetAction.Troubleshoot, AssetAction.Share, AssetAction.ShareLink, AssetAction.Archive, AssetAction.Favorite, AssetAction.Download,
  AssetAction.Delete, AssetAction.EditDateTime, AssetAction.EditLocation, AssetAction.Rotate,
  AssetAction.CreateCollage, AssetAction.CreateFilm, AssetAction.Lock, AssetAction.Stack, AssetAction.RemoveDeviceCopy,
  AssetAction.AddTo,
)
private val OWN_ALBUM = listOf(
  AssetAction.Troubleshoot, AssetAction.Share, AssetAction.ShareLink, AssetAction.Archive, AssetAction.Favorite, AssetAction.Download,
  AssetAction.Delete, AssetAction.EditDateTime, AssetAction.EditLocation, AssetAction.Rotate,
  AssetAction.CreateCollage, AssetAction.CreateFilm, AssetAction.Lock, AssetAction.Stack, AssetAction.RemoveDeviceCopy,
  AssetAction.RemoveFromAlbum, AssetAction.SetAlbumCover, AssetAction.AddTo, AssetAction.Slideshow,
)
private val OTHERS_ALBUM = listOf(
  AssetAction.Troubleshoot, AssetAction.Share, AssetAction.ShareLink, AssetAction.Download,
  AssetAction.CreateCollage, AssetAction.CreateFilm, AssetAction.RemoveDeviceCopy, AssetAction.AddTo,
  AssetAction.Slideshow,
)
private val SPACE = listOf(
  AssetAction.Troubleshoot, AssetAction.Share, AssetAction.Download,
  AssetAction.CreateCollage, AssetAction.CreateFilm, AssetAction.Favorite, AssetAction.ShareLink, AssetAction.RemoveFromSpace,
  AssetAction.AddTo,
)
private val SPACE_ALBUM = listOf(
  AssetAction.Troubleshoot, AssetAction.Share, AssetAction.Download, AssetAction.CreateCollage, AssetAction.CreateFilm, AssetAction.RemoveFromAlbum, AssetAction.AddTo,
)
private val PARTNER = listOf(
  AssetAction.Troubleshoot, AssetAction.Share, AssetAction.Download, AssetAction.CreateCollage, AssetAction.CreateFilm, AssetAction.AddTo,
)
private val DEVICE_ALBUM = listOf(
  AssetAction.Troubleshoot, AssetAction.Share, AssetAction.Delete, AssetAction.RemoveDeviceCopy, AssetAction.Upload, AssetAction.AddTo,
)
private val TRASH = listOf(AssetAction.Troubleshoot, AssetAction.Delete, AssetAction.Restore)
private val LOCKED = listOf(AssetAction.Troubleshoot, AssetAction.Share, AssetAction.Download, AssetAction.Delete, AssetAction.Lock)
