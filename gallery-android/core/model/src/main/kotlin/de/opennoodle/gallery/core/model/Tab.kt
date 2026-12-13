package de.opennoodle.gallery.core.model

/**
 * The places of the bar. The first four are the bar as it came, in the order a wide one shows them; the others are pages the user
 * may put in it, each its [route] shown as a tab. Saved by name: the order of the entries is free to change.
 */
enum class Tab {
  Photos, Albums, Spaces, Library,
  People, Places, Map, Memories, Favorites, Folders, Cleanup, Archive, Trash, SharedLinks, Partners;

  /** The page this place shows as its first one. Null: a tab of its own. */
  val route: Route?
    get() = when (this) {
      Photos, Albums, Spaces, Library -> null
      People -> Route.People
      Places -> Route.Places
      Map -> Route.Map()
      Memories -> Route.Memories
      Favorites -> Route.Photos(PhotoList.Favorites)
      Folders -> Route.Folder()
      Cleanup -> Route.Cleanup
      Archive -> Route.Photos(PhotoList.Archive)
      Trash -> Route.Photos(PhotoList.Trash)
      SharedLinks -> Route.SharedLinks
      Partners -> Route.Partners
    }

  /**
   * This tab, or the one that stands in its place: a bar the user arranged may hold one of Spaces and Albums, and a phone's and a
   * wide window's are arranged apart.
   */
  fun among(shown: List<Tab>): Tab = when {
    this in shown -> this
    this == Spaces && Albums in shown -> Albums
    this == Albums && Spaces in shown -> Spaces
    else -> Photos
  }

  companion object {
    /**
     * The bar as it came, before it was arranged, on a phone as on a wide window. Until the server has said what it can do, Spaces
     * keeps its place, so that no tab changes under the finger; nothing is asked of the server meanwhile.
     */
    fun shown(server: Capabilities): List<Tab> = Bar.tabs(null, false, BarOffers.of(server, cleanup = false))
  }
}
