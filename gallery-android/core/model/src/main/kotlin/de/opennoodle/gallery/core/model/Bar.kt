package de.opennoodle.gallery.core.model

/** Which places the server has: a place it lacks is left out of the bar, never an empty tab (iOS `ShellBar.offers`). */
data class BarOffers(val spaces: Boolean, val cleanup: Boolean, val trash: Boolean) {
  operator fun contains(tab: Tab): Boolean = when (tab) {
    Tab.Spaces -> spaces
    Tab.Cleanup -> cleanup
    Tab.Trash -> trash
    else -> true
  }

  companion object {
    /** Until the server has said, Spaces and the trash keep their places; cleanup comes once its probe has found it. */
    fun of(server: Capabilities, cleanup: Boolean) = BarOffers(
      spaces = Capability.SharedSpaces in server || !server.loaded,
      cleanup = cleanup,
      trash = Capability.Trash in server || !server.loaded,
    )
  }
}

/**
 * The bar (spec 6): the Library ([Tab.Photos]) first and Search last, both fixed, at most [limit] places with Search, arranged apart
 * for a phone and for a wide window. Search is no [Tab]: the shell adds it last.
 */
object Bar {
  /** A phone's bar: five, Search with them (iOS `ShellBar.most`). */
  const val MOST = 5

  /** A wide window's, small enough to stay: five as well. */
  const val MOST_WIDE = 5

  fun limit(wide: Boolean): Int = if (wide) MOST_WIDE else MOST

  /** Room both ways, as on a tablet: Spaces and Albums side by side. In dp. */
  fun isWide(width: Float, height: Float): Boolean = minOf(width, height) >= 600f

  /** Stored names as places: unknown ones dropped, the Library left out (it is always first), each once. Null: never arranged. */
  fun parse(names: List<String>?): List<Tab>? =
    names?.mapNotNull { name -> Tab.entries.firstOrNull { it.name == name } }?.filter { it != Tab.Photos }?.distinct()

  /** What is stored of [places]. */
  fun names(places: List<Tab>): List<String> = places.filter { it != Tab.Photos }.map { it.name }

  /** The tabs of the bar, without Search. [chosen] null: never arranged, so the bar is as it came, with [spacesInDock]. */
  fun tabs(chosen: List<Tab>?, wide: Boolean, spacesInDock: Boolean, offers: BarOffers): List<Tab> =
    if (chosen == null) standard(wide, spacesInDock, offers) else fitted(arranged(chosen).filter { it in offers }, limit(wide))

  /** As it came: Albums or Spaces on a phone, both on a wide window. */
  internal fun standard(wide: Boolean, spacesInDock: Boolean, offers: BarOffers): List<Tab> = when {
    wide -> listOf(Tab.Photos, Tab.Albums, Tab.Spaces, Tab.Library).filter { it in offers }
    offers.spaces && spacesInDock -> listOf(Tab.Photos, Tab.Spaces, Tab.Library)
    else -> listOf(Tab.Photos, Tab.Albums, Tab.Library)
  }

  /** The Library first, each place once. */
  internal fun arranged(list: List<Tab>): List<Tab> = listOf(Tab.Photos) + list.filter { it != Tab.Photos }.distinct()

  /** No more than [limit] with Search: the last of the others go. */
  internal fun fitted(list: List<Tab>, limit: Int): List<Tab> = list.take(limit - 1)
}

/**
 * The bar as the settings arrange it (iOS `BarArrangement`): [places] it shows, the Library first, and what else may go in it.
 * A place chosen earlier that the server does not have now is not shown, and is saved again after the others ([chosen]). Every
 * change returns the arrangement after it, or null when it is refused or changes nothing.
 */
class BarArrangement private constructor(
  val places: List<Tab>,
  private val kept: List<Tab>,
  /** What may be put in the bar. */
  val offered: List<Tab>,
  /** The most places, Search with them. */
  val limit: Int,
) {
  /** Search takes the last place. */
  val isFull: Boolean get() = places.size + 1 >= limit

  /** Offered, and not in the bar. */
  val others: List<Tab> get() = offered.filter { it !in places }

  /** What is saved: the bar, then the places kept for when the server has them again. */
  val chosen: List<Tab> get() = places.drop(1) + kept

  /** Into the bar at [at] (after the Library), or last. */
  fun add(tab: Tab, at: Int? = null): BarArrangement? {
    if (tab in places || tab !in offered || isFull) return null
    return with(places.toMutableList().apply { add(clamp(at ?: size, size), tab) })
  }

  fun remove(tab: Tab): BarArrangement? = if (tab == Tab.Photos || tab !in places) null else with(places - tab)

  /** To [index] of the bar as it is after the move. */
  fun move(tab: Tab, index: Int): BarArrangement? {
    val from = places.indexOf(tab)
    if (tab == Tab.Photos || from < 0) return null
    val rest = places.toMutableList().apply { removeAt(from) }
    val to = clamp(index, rest.size)
    if (to == from) return null
    return with(rest.apply { add(to, tab) })
  }

  /** One place earlier (-1) or later (+1), for TalkBack. */
  fun shift(tab: Tab, by: Int): BarArrangement? {
    val to = places.indexOf(tab) + by
    return if (to < 1 || to > places.lastIndex) null else move(tab, to)
  }

  override fun equals(other: Any?) = other is BarArrangement && other.places == places && other.kept == kept && other.offered == offered && other.limit == limit

  override fun hashCode() = places.hashCode()

  private fun with(places: List<Tab>) = BarArrangement(places, kept, offered, limit)

  /** After the Library. */
  private fun clamp(index: Int, size: Int) = index.coerceIn(1, maxOf(1, size))

  companion object {
    fun of(chosen: List<Tab>?, wide: Boolean, spacesInDock: Boolean, offers: BarOffers): BarArrangement {
      val all = chosen?.let(Bar::arranged) ?: Bar.standard(wide, spacesInDock, offers)
      val limit = Bar.limit(wide)
      return BarArrangement(
        Bar.fitted(all.filter { it in offers }, limit), all.filter { it !in offers && it != Tab.Photos },
        Tab.entries.filter { it != Tab.Photos && it in offers }, limit,
      )
    }
  }
}
