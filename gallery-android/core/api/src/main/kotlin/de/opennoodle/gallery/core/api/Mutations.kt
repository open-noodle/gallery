package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import java.time.OffsetDateTime

/** A change the user asks for. [assets] are those it is to act on: what [eligibility] gave. */
sealed interface Mutation {
  val assets: List<RemoteId>
  val verb: ActionVerb?

  /** Files of this phone it acts on too, or alone. */
  val copies: List<DeviceKey> get() = emptyList()

  /** Of the viewer, for anyone's photos (#763). */
  data class SetFavorite(override val assets: List<RemoteId>, val favorite: Boolean) : Mutation {
    override val verb get() = if (favorite) ActionVerb.Favorite else ActionVerb.Unfavorite
  }

  /** [deviceCopies] of [assets], which the trash of the phone gets first: who declines that declines the whole. */
  data class Trash(override val assets: List<RemoteId>, val deviceCopies: List<DeviceKey> = emptyList()) : Mutation {
    override val copies get() = deviceCopies
    override val verb get() = ActionVerb.Trash
  }

  data class Restore(override val assets: List<RemoteId>) : Mutation {
    override val verb get() = ActionVerb.Restore
  }

  /** The server first, so that nothing goes from the phone when it refuses. */
  data class DeleteForever(override val assets: List<RemoteId>, val deviceCopies: List<DeviceKey> = emptyList()) : Mutation {
    override val copies get() = deviceCopies
    override val verb get() = ActionVerb.DeleteForever
  }

  data class Archive(override val assets: List<RemoteId>) : Mutation {
    override val verb get() = ActionVerb.Archive
  }

  data class Unarchive(override val assets: List<RemoteId>) : Mutation {
    override val verb get() = ActionVerb.Unarchive
  }

  /** The phone's gallery would still show [deviceCopies]. */
  data class Lock(override val assets: List<RemoteId>, val deviceCopies: List<DeviceKey> = emptyList()) : Mutation {
    override val copies get() = deviceCopies
    override val verb get() = ActionVerb.Lock
  }

  /** The server asks for the PIN first. */
  data class Unlock(override val assets: List<RemoteId>) : Mutation {
    override val verb get() = ActionVerb.Unlock
  }

  data class SetDescription(val asset: RemoteId, val text: String) : Mutation {
    override val assets get() = listOf(asset)
    override val verb get() = null
  }

  /** 1 to 5, -1 for rejected, null for none. */
  data class SetRating(val asset: RemoteId, val rating: Int?) : Mutation {
    init {
      require(rating == null || rating == -1 || rating in 1..5)
    }

    override val assets get() = listOf(asset)
    override val verb get() = null
  }

  data class SetDateTime(override val assets: List<RemoteId>, val at: OffsetDateTime) : Mutation {
    override val verb get() = ActionVerb.EditDateTime
  }

  data class SetLocation(override val assets: List<RemoteId>, val latitude: Double, val longitude: Double) : Mutation {
    override val verb get() = ActionVerb.EditLocation
  }

  /** [created] are names of tags that are made first. */
  data class AddTags(override val assets: List<RemoteId>, val tags: Set<RemoteId>, val created: Set<String> = emptySet()) : Mutation {
    override val verb get() = ActionVerb.Tag
  }

  data class RemoveTag(override val assets: List<RemoteId>, val tag: RemoteId) : Mutation {
    override val verb get() = null
  }

  /** The first becomes the cover. */
  data class Stack(override val assets: List<RemoteId>) : Mutation {
    override val verb get() = ActionVerb.Stack
  }

  data class Unstack(override val assets: List<RemoteId>, val stacks: Set<RemoteId>) : Mutation {
    override val verb get() = ActionVerb.Unstack
  }

  data class SetStackCover(val stack: RemoteId, val asset: RemoteId) : Mutation {
    override val assets get() = listOf(asset)
    override val verb get() = null
  }

  data class SetAlbumCover(val album: RemoteId, val asset: RemoteId) : Mutation {
    override val assets get() = listOf(asset)
    override val verb get() = ActionVerb.SetAlbumCover
  }

  data class RemoveFromAlbum(val album: RemoteId, override val assets: List<RemoteId>) : Mutation {
    override val verb get() = ActionVerb.RemoveFromAlbum
  }

  /** Everything the viewer has in the trash. */
  data object EmptyTrash : Mutation {
    override val assets get() = emptyList<RemoteId>()
    override val verb get() = ActionVerb.DeleteForever
  }

  data object RestoreTrash : Mutation {
    override val assets get() = emptyList<RemoteId>()
    override val verb get() = ActionVerb.Restore
  }

  /** Copies on this phone of photos the server has: only those it has byte for byte, as read and asked just before. */
  data class RemoveDeviceCopies(override val copies: List<DeviceKey>) : Mutation {
    override val assets get() = emptyList<RemoteId>()
    override val verb get() = ActionVerb.RemoveDeviceCopy
  }

  /** Files of this phone, whatever the server has: the user was told so. */
  data class DeleteDeviceFiles(override val copies: List<DeviceKey>) : Mutation {
    override val assets get() = emptyList<RemoteId>()
    override val verb get() = ActionVerb.DeleteFromDevice
  }
}

/** What came of it. What failed is as it was, as far as the server said. */
class MutationResult(
  val done: List<RemoteId>,
  val failed: Map<RemoteId, AppError> = emptyMap(),
  /** Takes back what was [done]. Only archiving, the trash, restoring and unlocking can be. */
  val undo: Mutation? = null,
  /** The user declined the system's question about the phone's copies, so nothing was done. */
  val declined: Boolean = false,
  /** The phone's copies that went, and those that stayed. */
  val deviceDeleted: Int = 0,
  val deviceKept: Int = 0,
  /** As counted by the server, where it does not say which. */
  val count: Int = done.size,
  /** Of what has no photos to name. */
  val error: AppError? = failed.values.firstOrNull(),
) {
  val isSuccess: Boolean get() = error == null && !declined
}

/** Favorite, archive, trash and the rest. */
interface AssetMutationsPort {
  /** Hearts given and taken, as the server confirmed them: for what shows photos the database does not follow. */
  val favorites: Flow<Mutation.SetFavorite> get() = emptyFlow()

  /**
   * Begins at once and goes on whatever becomes of the caller. The server is told in steps, and what it confirmed shows at once.
   * Without the server it fails at once, and nothing is kept for later (offline edits could conflict). Those that share photos run in the order they came.
   */
  fun start(mutation: Mutation): Deferred<MutationResult>

  /** [png] as the signed-in user's picture. Null when it is, else why not. */
  suspend fun setProfilePicture(png: ByteArray): AppError?
}
