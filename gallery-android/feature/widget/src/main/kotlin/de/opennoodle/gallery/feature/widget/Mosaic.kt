package de.opennoodle.gallery.feature.widget

import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.ui.design.strings.S

/** A day said as the platform names it: today, yesterday, a weekday within the week, else the date. Epoch milliseconds. */
data class WidgetDay(val at: Long)

/** One cell of a mosaic: its photo, and from medium up where a tap on it goes. */
data class MosaicCell(val photo: ShelfPhoto, val link: String? = null)

/**
 * What a mosaic shows at one size (`specs/2026-12-15-native-widgets-design.md`, "5. Album or Space mosaic"): a [message], or the
 * collection by [name] with its [cells], up to four, five or nine. [family] is `album` or `space`; [color] a Space's. [countText] says
 * how many photos it has ("612 photos"); [detail], on the large size of a Space, who added the last and the day ("Ana, Sunday").
 */
data class MosaicPlan(
  val message: StatusMessage? = null,
  val name: String? = null,
  val family: String? = null,
  val color: String? = null,
  val count: Int? = null,
  val countText: WidgetText? = null,
  val detail: WidgetText? = null,
  val cells: List<MosaicCell> = emptyList(),
  /** Where a tap on the widget goes, without the scheme; null: the app. */
  val link: String? = null,
  val reload: PlanReload = PlanReload.Never,
  /** The source the app should prepare. */
  val wish: WidgetSource? = null,
)

object MosaicPlanner {
  /** A mosaic says "Sunday": it is drawn again at least this often, or when the app writes the shelf. */
  const val AGAIN = 6 * 60 * 60 * 1000L

  /** Cells by size: two by two, one large and two by two beside it, three by three. */
  fun cellsOf(family: String): Int = when (family) {
    WidgetRefresher.SMALL -> 4
    WidgetRefresher.MEDIUM -> 5
    else -> 9
  }

  /**
   * A mosaic of [source] (`album:<id>` or `space:<id>`; any other identity, or none, is not found, never another collection) at
   * [family]. Its photos are the facts' `newest` (by upload time), after a Space's `recent` (newest taken), none twice.
   */
  fun plan(source: WidgetSource?, contents: ShelfContents, family: String, now: Long): MosaicPlan {
    val shelf = when (contents) {
      ShelfContents.SignedOut -> return MosaicPlan(StatusMessage.SignedOut)
      ShelfContents.Waiting -> return MosaicPlan(StatusMessage.PhotosWaiting, wish = source?.takeIf { it.isMosaicSource })
      is ShelfContents.Ready -> contents.shelf
    }
    val retry = PlanReload.After(now + WidgetPlanner.RETRY)
    val (missing, empty, link) = when (source) {
      is WidgetSource.Album -> Triple(StatusMessage.AlbumMissing, StatusMessage.AlbumEmpty, "album?id=${source.id}")
      is WidgetSource.Space -> Triple(StatusMessage.SpaceMissing, StatusMessage.SpaceEmpty, "space?id=${source.id}")
      else -> return MosaicPlan(StatusMessage.AlbumMissing, reload = retry)
    }
    val collection = shelf.collection(source) ?: return MosaicPlan(missing, reload = retry)
    val facts = shelf.facts[source.identity]
    val newest = facts?.newest ?: return MosaicPlan(StatusMessage.PhotosWaiting, wish = source)
    val recent = if (source is WidgetSource.Space) facts.recent.orEmpty() else emptyList()
    val photos = (recent + newest).distinctBy { it.id }
    if (photos.isEmpty()) return MosaicPlan(empty, reload = retry, wish = source)
    val large = family != WidgetRefresher.SMALL && family != WidgetRefresher.MEDIUM
    val at = facts.lastActivityAt
    val detail = when {
      !large || source !is WidgetSource.Space || at == null -> null
      facts.lastContributor != null -> WidgetText.of(S.widget_mosaic_added_by, "name" to facts.lastContributor.name, "day" to WidgetDay(at))
      else -> WidgetText.of(S.widget_pulse_last_added, "time" to WidgetDay(at))
    }
    val small = family == WidgetRefresher.SMALL
    return MosaicPlan(
      name = facts.name ?: collection.name, family = collection.family, color = facts.color.takeIf { source is WidgetSource.Space },
      count = facts.count, countText = facts.count?.let { WidgetText.of(S.widget_mosaic_photos, "count" to it) }, detail = detail,
      cells = photos.take(cellsOf(family)).map { MosaicCell(it, if (small) null else it.link) }, link = link,
      reload = PlanReload.After(now + AGAIN), wish = source,
    )
  }

  private val WidgetSource.isMosaicSource get() = this is WidgetSource.Album || this is WidgetSource.Space
}

/** The photos a mosaic draws. */
internal fun MosaicPlan.photoIds(): List<RemoteId> = cells.map { it.photo.id }
