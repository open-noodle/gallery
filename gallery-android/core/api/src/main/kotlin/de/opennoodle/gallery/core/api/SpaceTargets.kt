package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.RemoteId

/** What the picker does when not every photo of a selection may go into a space. */
enum class SpacePick {
  /** No space can be picked, as in the Flutter app. */
  AllOrNothing,

  /** Only the viewer's own photos go, and the picker says how many stay out. */
  OwnOnly;

  companion object {
    /** The owner has not confirmed [OwnOnly] yet. */
    val Default = AllOrNothing
  }
}

enum class SpacePickProblem { NotYours, Locked, TooMany }

sealed interface SpaceTargets {
  class Blocked(val problem: SpacePickProblem) : SpaceTargets

  /** [leftOut] photos belong to others. */
  class Open(val assets: List<AssetFacts>, val leftOut: Int) : SpaceTargets
}

/**
 * Whether [selection] can be added to a space. The server takes a request only when every photo of it is the sender's to share;
 * what is only on this phone is uploaded as theirs. Nobody signed in: nothing can.
 */
fun spaceTargets(selection: List<AssetFacts>, viewer: RemoteId?, pick: SpacePick = SpacePick.Default): SpaceTargets {
  if (selection.any { it.isLocked }) return SpaceTargets.Blocked(SpacePickProblem.Locked)
  val others = if (viewer == null) selection else selection.filter { it.isServerPhoto && it.owner != viewer }
  val own = if (others.isEmpty()) selection else selection - others.toSet()
  if (others.isNotEmpty() && (pick == SpacePick.AllOrNothing || own.isEmpty())) return SpaceTargets.Blocked(SpacePickProblem.NotYours)
  if (own.size > MAX_SPACE_ASSETS) return SpaceTargets.Blocked(SpacePickProblem.TooMany)
  return SpaceTargets.Open(own, others.size)
}

/** Of one request, as the server has it. */
const val MAX_SPACE_ASSETS = 50_000
