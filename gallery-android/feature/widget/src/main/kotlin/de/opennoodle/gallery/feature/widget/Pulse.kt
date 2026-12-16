package de.opennoodle.gallery.feature.widget

import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey

/** A moment said relative to when a widget is drawn ("2 h ago"). Epoch milliseconds. */
data class WidgetTime(val at: Long)

/**
 * What a widget says: the string [key] with its [args] (numbers, texts and [WidgetTime]s), or a text the app has already [said] in the
 * viewer's language. The shared fixtures write it `{key, args}` or `{said}`.
 */
data class WidgetText(val key: StringKey? = null, val args: Map<String, Any> = emptyMap(), val said: String? = null) {
  companion object {
    fun of(key: StringKey, vararg args: Pair<String, Any>) = WidgetText(key, args.toMap())
    fun said(text: String) = WidgetText(said = text)
  }
}

/** What a widget of the shelf's facts says instead of them. [key] is the string's, and the shared fixtures' name of it. */
enum class StatusMessage(val key: String) {
  SignedOut("widget_signed_out"),
  SpaceMissing("widget_space_missing"),
  PhotosWaiting("widget_photos_waiting"),
  NoSpaces("spaces_empty_title"),
  BackupWaiting("widget_backup_open_app"),
  AlbumMissing("widget_album_missing"),
  AlbumEmpty("widget_album_empty"),
  SpaceEmpty("widget_space_empty"),
  PersonMissing("widget_person_missing"),
  PersonEmpty("widget_person_empty"),
  BirthdaysWaiting("widget_birthdays_waiting"),
  BirthdaysMissing("widget_birthdays_missing"),
  CleanupWaiting("widget_cleanup_waiting"),
  CleanupUnavailable("widget_cleanup_unavailable"),
}

/**
 * One Space as a pulse shows it at one size (`specs/2026-12-15-native-widgets-design.md`, "3. Space pulse"). [count]: the new count,
 * null when nothing is new, the Space was never opened or the server does not say. [photos]: its newest, up to four, while something
 * is new; [more]: the new photos past them, said on the last.
 */
data class PulseCard(
  val id: RemoteId,
  val name: String,
  val color: String? = null,
  val count: Int? = null,
  val caption: WidgetText? = null,
  val detail: WidgetText? = null,
  val contributor: ShelfContributor? = null,
  val cover: ShelfPhoto? = null,
  val photos: List<ShelfPhoto> = emptyList(),
  val more: Int? = null,
  /** The lock screen's rectangle and inline line (iOS); Android draws neither. */
  val row: WidgetText? = null,
  val inline: WidgetText? = null,
) {
  val link: String get() = linkOf(id)
}

/** One row of the large list of All Spaces: [count] is the badge in the Space's colour. */
data class PulseRow(val id: RemoteId, val name: String, val color: String?, val cover: ShelfPhoto?, val count: Int?, val text: WidgetText?) {
  val link: String get() = linkOf(id)
}

/** What a pulse shows at one size: a [message], one Space as a [space] card, or with [title] the large list of All Spaces. */
data class PulsePlan(
  val message: StatusMessage? = null,
  val space: PulseCard? = null,
  val title: WidgetText? = null,
  val subtitle: WidgetText? = null,
  val rows: List<PulseRow> = emptyList(),
  /** Where a tap on the widget goes, without the scheme; null: the app. */
  val link: String? = null,
  val reload: PlanReload = PlanReload.Never,
  /** The source the app should prepare. */
  val wish: WidgetSource? = null,
  /** Raised while something is new (iOS). */
  val relevance: Double? = null,
)

private fun linkOf(space: RemoteId) = "space?id=$space"

object PulsePlanner {
  /** Rows of the large list. */
  const val ROWS = 5

  /** A pulse says "2 h ago": it is drawn again at least this often, or when the app writes the shelf. */
  const val AGAIN = 6 * 60 * 60 * 1000L

  private const val RELEVANT = 0.5

  private class Known(val identity: String, val id: RemoteId, val name: String, val facts: ShelfFacts) {
    val newCount get() = facts.newCount
    val hasNew get() = (facts.newCount ?: 0) > 0
    val neverOpened get() = facts.neverOpened == true

    /** The new count as a number to show: not for a Space never opened, which is new to the viewer instead. */
    val count get() = facts.newCount?.takeIf { it > 0 && !neverOpened }
  }

  /**
   * A pulse of [source] (`space:<id>`, or `spaces`; any other identity is not found, never another Space) at [family], the system's
   * name of the size. All Spaces orders those with new photos first, then by last activity (none last), then by name ignoring case,
   * then by id: the large size lists the first five, the others show the first.
   */
  fun plan(source: WidgetSource, contents: ShelfContents, family: String, now: Long): PulsePlan {
    val shelf = when (contents) {
      ShelfContents.SignedOut -> return PulsePlan(StatusMessage.SignedOut)
      ShelfContents.Waiting -> return PulsePlan(StatusMessage.PhotosWaiting, reload = PlanReload.After(now + WidgetPlanner.RETRY), wish = source)
      is ShelfContents.Ready -> contents.shelf
    }
    val collections = shelf.collections.filter { it.family == ShelfCollection.SPACE }
    fun known(collection: ShelfCollection): Known? {
      val id = (collection.source as? WidgetSource.Space)?.id ?: return null
      val facts = shelf.facts[collection.identity] ?: return null
      return Known(collection.identity, id, facts.name ?: collection.name, facts)
    }
    val again = PlanReload.After(now + AGAIN)
    return when (source) {
      is WidgetSource.Space -> {
        val collection = collections.firstOrNull { it.identity == source.identity }
          ?: return PulsePlan(StatusMessage.SpaceMissing, reload = PlanReload.After(now + WidgetPlanner.RETRY))
        val space = known(collection) ?: return PulsePlan(StatusMessage.PhotosWaiting, reload = PlanReload.Never, wish = source)
        card(space, family, source, again)
      }
      WidgetSource.Spaces -> {
        val spaces = collections.mapNotNull(::known).sortedWith(
          compareByDescending<Known> { it.hasNew }.thenBy { it.facts.lastActivityAt == null }.thenByDescending { it.facts.lastActivityAt ?: 0 }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { "${it.id}" },
        )
        if (spaces.isEmpty()) return PulsePlan(StatusMessage.NoSpaces, reload = PlanReload.After(now + WidgetPlanner.RETRY))
        if (family != WidgetRefresher.LARGE && family != EXTRA_LARGE) return card(spaces.first(), family, source, again)
        val withNew = spaces.count { it.hasNew }
        PulsePlan(
          title = WidgetText.of(S.widget_pulse_spaces),
          subtitle = if (withNew > 0) WidgetText.of(S.widget_pulse_spaces_with_new, "count" to withNew) else WidgetText.of(S.widget_pulse_up_to_date),
          rows = spaces.take(ROWS).map { PulseRow(it.id, it.name, it.facts.color, it.facts.cover, it.count, said(it, it.facts.lastContributor?.name)) },
          link = "spaces", reload = again, wish = source, relevance = RELEVANT.takeIf { withNew > 0 },
        )
      }
      else -> PulsePlan(StatusMessage.SpaceMissing, reload = PlanReload.After(now + WidgetPlanner.RETRY))
    }
  }

  /** "23 new · Ana · 2 h ago", "41 new · Sunday", "New to you · 612 photos", "Up to date"; null where the server does not say. */
  private fun said(space: Known, who: String?): WidgetText? {
    val count = space.newCount ?: return null
    val at = space.facts.lastActivityAt
    return when {
      space.neverOpened && count > 0 -> WidgetText.of(S.widget_pulse_new_to_you, "count" to count)
      count <= 0 -> WidgetText.of(S.widget_pulse_up_to_date)
      at == null -> WidgetText.of(S.widget_pulse_count_new, "count" to count)
      who != null -> WidgetText.of(S.widget_pulse_row, "count" to count, "name" to who, "time" to WidgetTime(at))
      else -> WidgetText.of(S.widget_pulse_row_time, "count" to count, "time" to WidgetTime(at))
    }
  }

  private fun card(space: Known, family: String, source: WidgetSource, reload: PlanReload): PulsePlan {
    val facts = space.facts
    val base = PulseCard(space.id, space.name, facts.color)
    val count = space.newCount
    val shown = when (family) {
      CIRCULAR -> base.copy(count = space.count)
      RECTANGULAR -> base.copy(row = said(space, facts.lastContributor?.name))
      INLINE -> base.copy(
        inline = when {
          count == null -> null
          space.neverOpened && count > 0 -> WidgetText.of(S.widget_pulse_new_to_you, "count" to count)
          count > 0 -> WidgetText.of(S.widget_pulse_inline, "count" to count, "space" to space.name)
          else -> WidgetText.of(S.widget_pulse_up_to_date)
        },
      )
      else -> {
        val small = family == WidgetRefresher.SMALL
        val caption = when {
          count == null -> null
          space.neverOpened && count > 0 -> WidgetText.of(S.widget_pulse_new_to_you, "count" to count)
          count <= 0 -> WidgetText.of(S.widget_pulse_up_to_date)
          !small && facts.lastContributor != null -> WidgetText.of(S.widget_pulse_new_from, "name" to facts.lastContributor.name)
          else -> WidgetText.of(S.widget_pulse_new_photos)
        }
        val at = facts.lastActivityAt
        val photos = if (small || !space.hasNew) emptyList() else facts.recent.orEmpty().take(ShelfWriter.RECENT)
        base.copy(
          count = space.count, caption = caption, contributor = facts.lastContributor, cover = facts.cover,
          detail = if (small || count == null || at == null) null else WidgetText.of(S.widget_pulse_last_added, "time" to WidgetTime(at)),
          photos = photos, more = photos.takeIf { it.isNotEmpty() }?.let { (count!! - it.size).takeIf { more -> more > 0 } },
        )
      }
    }
    return PulsePlan(space = shown, link = shown.link, reload = reload, wish = source, relevance = RELEVANT.takeIf { space.hasNew })
  }

  const val CIRCULAR = "accessoryCircular"
  const val RECTANGULAR = "accessoryRectangular"
  const val INLINE = "accessoryInline"
  const val EXTRA_LARGE = "systemExtraLarge"
}
