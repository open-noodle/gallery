package de.opennoodle.gallery.core.model.collections

import kotlinx.serialization.Serializable

/**
 * How big the cards of a list are (Spaces, Albums, People): a pinch steps between them, and the smaller they are the less they
 * say. Stored by name.
 */
@Serializable
enum class CardDensity {
  Large, Medium, Small;

  /** Pinched apart. */
  val bigger: CardDensity? get() = when (this) {
    Large -> null
    Medium -> Large
    Small -> Medium
  }

  /** Pinched together. */
  val smaller: CardDensity? get() = when (this) {
    Large -> Medium
    Medium -> Small
    Small -> null
  }
}
