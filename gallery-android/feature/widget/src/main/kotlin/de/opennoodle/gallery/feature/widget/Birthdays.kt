package de.opennoodle.gallery.feature.widget

import de.opennoodle.gallery.ui.design.strings.S
import java.time.Instant
import java.time.ZoneId

/** A day said as its date, day and abbreviated month ("22 Dec"): its start where the phone is, epoch milliseconds. */
data class WidgetDate(val at: Long)

/**
 * One birthday as a Birthdays widget lists it: who ([identity], [name], [face], the Space they are of as [spaceName], null under a
 * Space's own list), [title] ("Mia turns 4", or "Mia's birthday" without a year), the [day] it falls on (its start where the phone is,
 * epoch milliseconds), [whenText] `today` or `tomorrow` (else null), and where a tap on it goes.
 */
data class BirthdayRow(
  val identity: String,
  val name: String,
  val title: WidgetText,
  val day: Long,
  val whenText: String? = null,
  val face: String? = null,
  val spaceName: String? = null,
  val isPet: Boolean = false,
  val link: String,
) {
  val source: WidgetSource get() = WidgetSource.of(identity)
}

/**
 * What a Birthdays widget shows at one size (`specs/2026-12-15-native-widgets-design.md`, "7. Birthdays"; the shared fixture
 * `birthdays.json` says each field per size): a [message], or a [header], the [rows] of the size, and on a [quiet] day (nobody today or
 * tomorrow) a [title] saying so; [detail] the others of today and tomorrow or the next one; [today] the medium size's date; [more] the
 * rows the medium size has no room for. [next] is the next local midnight, when the words change.
 */
data class BirthdaysPlan(
  val message: StatusMessage? = null,
  val quiet: Boolean? = null,
  val header: WidgetText? = null,
  val title: WidgetText? = null,
  val subtitle: WidgetText? = null,
  val detail: WidgetText? = null,
  /** The start of today, epoch milliseconds: the medium size says the date. */
  val today: Long? = null,
  val rows: List<BirthdayRow> = emptyList(),
  val more: WidgetText? = null,
  /** The lock screen's inline line (iOS). */
  val inline: WidgetText? = null,
  /** Where a tap on the widget goes, without the scheme; null: the app. */
  val link: String? = null,
  val next: Long? = null,
  val reload: PlanReload = PlanReload.Never,
  /** The source the app should prepare. */
  val wish: WidgetSource? = null,
  /** Raised on a day with a birthday today (iOS). */
  val relevance: Double? = null,
)

object BirthdaysPlanner {
  /** Shown are birthdays up to this many days ahead, today being the day 0. */
  const val DAYS = 30

  /** Rows at medium: today's and tomorrow's, or on a quiet day the next. */
  const val MEDIUM_ROWS = 2

  /** Rows at large. */
  const val LARGE_ROWS = 6

  const val RECTANGULAR = "accessoryRectangular"
  const val INLINE = "accessoryInline"

  /** The list everyone's and the favorites' birthdays are read from. */
  const val EVERYONE = "birthdays"

  /** The shelf's list [source] reads: `birthdays`, or a Space's own; null for a source that is no Birthdays one. */
  fun listOf(source: WidgetSource): String? = when (source) {
    is WidgetSource.Birthdays -> if (source.of is WidgetSource.Birthdays.Whose.Space) source.identity else EVERYONE
    else -> null
  }

  /**
   * A Birthdays widget of [source] (`birthdays`, `birthdays:favorites` or `birthdays:space:<id>`; none is everyone's, any other identity
   * is not found, never everyone's) at [family], at [now] by the calendar of [zone].
   */
  fun plan(source: WidgetSource?, contents: ShelfContents, family: String, now: Long, zone: ZoneId = ZoneId.systemDefault()): BirthdaysPlan {
    val chosen = source ?: WidgetSource.Birthdays(null)
    val retry = PlanReload.After(now + WidgetPlanner.RETRY)
    val shelf = when (contents) {
      ShelfContents.SignedOut -> return BirthdaysPlan(StatusMessage.SignedOut)
      ShelfContents.Waiting -> return BirthdaysPlan(StatusMessage.BirthdaysWaiting, wish = chosen.takeIf { it is WidgetSource.Birthdays })
      is ShelfContents.Ready -> contents.shelf
    }
    if (chosen !is WidgetSource.Birthdays) return BirthdaysPlan(StatusMessage.BirthdaysMissing, reload = retry)
    val whose = chosen.of
    if (whose is WidgetSource.Birthdays.Whose.Space && shelf.collection(WidgetSource.Space(whose.id)) == null) {
      return BirthdaysPlan(StatusMessage.SpaceMissing, reload = retry)
    }
    val list = shelf.birthdays[listOf(chosen)] ?: return BirthdaysPlan(StatusMessage.BirthdaysWaiting, wish = chosen)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val ahead = list.asSequence()
      .filter { whose != WidgetSource.Birthdays.Whose.Favorites || it.isFavorite }
      .mapNotNull { person -> row(person, NextBirthday.of(person.birthDate, today) ?: return@mapNotNull null, zone, whose is WidgetSource.Birthdays.Whose.Space) }
      .filter { (_, inDays) -> inDays <= DAYS }
      .sortedWith(compareBy<Pair<BirthdayRow, Int>> { it.second }.thenBy { it.first.name.lowercase() }.thenBy { it.first.identity })
      .map { it.first }.toList()
    val soon = ahead.filter { it.whenText != null }
    val quiet = soon.isEmpty()
    val first = soon.firstOrNull()
    val next = nextMidnight(now, zone)
    val base = BirthdaysPlan(
      quiet = quiet, link = "people", next = next, reload = PlanReload.After(next), wish = chosen,
      relevance = 1.0.takeIf { soon.any { it.whenText == TODAY } },
    )
    val title = WidgetText.of(S.widget_birthdays_title)
    // The others of today and tomorrow after the first, or on a quiet day the next one.
    val others = soon.drop(1)
    val detail = when {
      quiet -> ahead.firstOrNull()?.let { WidgetText.of(S.widget_birthdays_next, "name" to it.name, "date" to WidgetDate(it.day)) }
      others.size == 1 -> WidgetText.of(if (others[0].whenText == TODAY) S.widget_birthdays_and_today else S.widget_birthdays_and_tomorrow, "name" to others[0].name)
      others.size > 1 -> WidgetText.of(S.widget_birthdays_and_more, "count" to others.size)
      else -> null
    }
    val quietTitle = if (ahead.isEmpty()) WidgetText.of(S.widget_birthdays_none) else WidgetText.of(S.widget_birthdays_none_soon)
    return when (family) {
      WidgetRefresher.SMALL -> if (first == null) {
        base.copy(header = title, title = quietTitle, detail = detail)
      } else {
        base.copy(header = WidgetText.of(if (first.whenText == TODAY) S.widget_birthdays_today else S.widget_birthdays_tomorrow), rows = listOf(first), detail = detail)
      }
      WidgetRefresher.MEDIUM -> {
        val medium = base.copy(header = title, today = today.atStartOfDay(zone).toInstant().toEpochMilli())
        if (quiet) {
          medium.copy(title = quietTitle, rows = ahead.take(MEDIUM_ROWS))
        } else {
          medium.copy(rows = soon.take(MEDIUM_ROWS), more = (soon.size - MEDIUM_ROWS).takeIf { it > 0 }?.let { WidgetText.of(S.widget_birthdays_and_more, "count" to it) })
        }
      }
      RECTANGULAR -> base.copy(header = title, title = first?.let(::line) ?: quietTitle, detail = detail)
      INLINE -> base.copy(inline = first?.let(::line) ?: detail ?: quietTitle)
      else -> base.copy(
        header = title, subtitle = WidgetText.of(S.widget_birthdays_next_30_days), rows = ahead.take(LARGE_ROWS),
        title = quietTitle.takeIf { ahead.isEmpty() },
      )
    }
  }

  /** [person]'s row, with how many days ahead their birthday is; null for one who is no person (an identity of another kind). */
  private fun row(person: ShelfBirthday, coming: NextBirthday, zone: ZoneId, ofSpace: Boolean): Pair<BirthdayRow, Int>? {
    val link = when (val source = person.source) {
      is WidgetSource.Person -> "people?id=${source.id}"
      is WidgetSource.SpacePerson -> "people?id=${source.person}&space=${source.space}"
      else -> return null
    }
    val title = coming.turning?.let { WidgetText.of(S.widget_person_turns, "name" to person.name, "age" to it) }
      ?: WidgetText.of(S.birthday_memory_title, "name" to person.name)
    val whenText = when (coming.inDays) {
      0 -> TODAY
      1 -> TOMORROW
      else -> null
    }
    return BirthdayRow(
      person.identity, person.name, title, coming.on.atStartOfDay(zone).toInstant().toEpochMilli(), whenText, person.face,
      person.spaceName.takeIf { !ofSpace }, person.isPet, link,
    ) to coming.inDays
  }

  /** "Mia turns 4 today", or "Mia's birthday tomorrow" without a year. */
  private fun line(row: BirthdayRow): WidgetText {
    val today = row.whenText == TODAY
    val age = (row.title.args["age"] as? Int)?.takeIf { row.title.key == S.widget_person_turns }
    return if (age != null) WidgetText.of(if (today) S.widget_birthdays_turns_today else S.widget_birthdays_turns_tomorrow, "name" to row.name, "age" to age)
    else WidgetText.of(if (today) S.widget_birthdays_birthday_today else S.widget_birthdays_birthday_tomorrow, "name" to row.name)
  }

  const val TODAY = "today"
  const val TOMORROW = "tomorrow"
}
