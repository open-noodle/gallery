package de.opennoodle.gallery.core.model

/** The places of the bar, in the order a wide one shows them. */
enum class Tab {
  Photos, Albums, Spaces, Library;

  /** This tab, or the one that stands in its place: a phone has one place for Spaces or Albums. */
  fun among(shown: List<Tab>): Tab = when {
    this in shown -> this
    this == Spaces && Albums in shown -> Albums
    this == Albums && Spaces in shown -> Spaces
    else -> Photos
  }

  companion object {
    /**
     * [both]: there is room for Spaces and Albums side by side. Until the server has said what it can do, Spaces keeps its
     * place, so that no tab changes under the finger; nothing is asked of the server meanwhile.
     */
    fun shown(both: Boolean, spacesInDock: Boolean, server: Capabilities): List<Tab> {
      val spaces = Capability.SharedSpaces in server || !server.loaded
      return when {
        both -> entries.filter { it != Spaces || spaces }
        spaces && spacesInDock -> listOf(Photos, Spaces, Library)
        else -> listOf(Photos, Albums, Library)
      }
    }
  }
}
