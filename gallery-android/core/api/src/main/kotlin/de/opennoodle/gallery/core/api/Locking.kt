package de.opennoodle.gallery.core.api

/** What is asked before photos go into the locked folder. */
enum class LockQuestion {
  /** The phone's gallery goes on showing its copies: none is deleted before the backup was proven (spec 10, slice 11). */
  DeviceCopiesStay,

  /** Other apps will not find them any more. */
  DeviceCopiesGo,
}

/** What moving photos into the locked folder, or out of it, comes to. Where [question] is null nothing is asked. */
class Locking(val mutation: Mutation, val question: LockQuestion?) {
  companion object {
    /** Of what [eligibility] says of [AssetAction.Lock]. Null for what is neither. */
    fun of(eligible: Eligibility.Enabled, deviceDeletion: Boolean = false): Locking? {
      val assets = eligible.targets.mapNotNull { it.ref.remote }
      val copies = eligible.targets.mapNotNull { it.ref.device }
      return when (eligible.verb) {
        ActionVerb.Lock -> Locking(
          Mutation.Lock(assets, copies),
          if (copies.isEmpty()) null else if (deviceDeletion) LockQuestion.DeviceCopiesGo else LockQuestion.DeviceCopiesStay,
        )
        // Unlocking leaves the phone alone, and the photos were asked for with the PIN.
        ActionVerb.Unlock -> Locking(Mutation.Unlock(assets), null)
        else -> null
      }
    }
  }
}

/** The same photo as if the phone had no copy of it. */
fun AssetDetails.withoutDevice(): AssetDetails = AssetDetails(
  de.opennoodle.gallery.core.model.AssetRef(ref.row, ref.remote ?: return this), owner, kind, name, createdAt, localDateTime, width, height, durationMs, isFavorite,
  isEdited, motionVideo, isMotion, isAnimated, visibility, deletedAt, uploadedAt, stack, library, thumbHash, null, orientation,
)

/** Names of photos are written where others look: notifications, lists of what is under way. Not those behind the PIN. */
val AssetDetails.nameForOthers: String get() = if (visibility == AssetVisibility.Locked) "" else name
