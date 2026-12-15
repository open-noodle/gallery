package de.opennoodle.gallery.feature.widget

import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.ui.design.strings.S
import java.time.Instant
import java.time.LocalDate
import java.time.MonthDay
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * A person's next birthday (`specs/2026-12-15-native-widgets-design.md`, "6. Person"): [on] the day, [inDays] from today, and the age
 * they turn then, null without a birth year. A 29 February birthday falls on 28 February in other years; one born today or later has
 * none yet.
 */
data class NextBirthday(val on: LocalDate, val inDays: Int, val turning: Int?) {
  /** Within 7 days, today included: the widget says so. */
  val isClose: Boolean get() = inDays < CLOSE_DAYS

  companion object {
    const val CLOSE_DAYS = 7

    /** [birthDate] as the shelf writes it, `yyyy-MM-dd`, or `--MM-dd` without a year; null where it cannot be read. */
    fun of(birthDate: String, today: LocalDate): NextBirthday? {
      val (year, day) = parse(birthDate) ?: return null
      val thisYear = day.atYear(today.year)
      val on = if (thisYear.isBefore(today)) day.atYear(today.year + 1) else thisYear
      val turning = year?.let { on.year - it }
      // Born today or later: their first birthday is a year away at least, and nobody says so yet.
      if (turning != null && turning < 1) return null
      return NextBirthday(on, ChronoUnit.DAYS.between(today, on).toInt(), turning)
    }

    private fun parse(text: String): Pair<Int?, MonthDay>? = try {
      if (text.startsWith("--")) null to MonthDay.parse(text) else LocalDate.parse(text).let { it.year to MonthDay.from(it) }
    } catch (_: java.time.format.DateTimeParseException) {
      null
    }
  }
}

/** The first moment of the next day where the phone is, epoch milliseconds: the day's words change then. */
internal fun nextMidnight(now: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
  Instant.ofEpochMilli(now).atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

/** A day said as its weekday ("Saturday"): its start where the phone is, epoch milliseconds. */
data class WidgetWeekday(val at: Long)

/** A close birthday's words: at small a [title] ("Mia turns 4") and [whenText] ("on Saturday"), at medium one [line] ("Turns 4 on Saturday"). */
data class PersonBirthday(val title: WidgetText? = null, val whenText: WidgetText? = null, val line: WidgetText? = null)

/**
 * What a person widget shows at one size (`specs/2026-12-15-native-widgets-design.md`, "6. Person"): a [message], or the person by
 * [name] with their [face] (the shelf's name of its picture; null: none), at small a [backdrop] photo drawn blurred, at medium up to two
 * recent [photos]; [countText] ("342 photos") unless a close [birthday] is said instead; [newText] ("12 new this week") at medium.
 */
data class PersonPlan(
  val message: StatusMessage? = null,
  /** `person:` or `space-person:`, whose face is drawn. */
  val source: WidgetSource? = null,
  val name: String? = null,
  val face: String? = null,
  val backdrop: ShelfPhoto? = null,
  val photos: List<ShelfPhoto>? = null,
  val countText: WidgetText? = null,
  val newText: WidgetText? = null,
  val birthday: PersonBirthday? = null,
  /** The next local midnight, while a birthday is up to seven days ahead: what is shown changes then. Epoch milliseconds. */
  val next: Long? = null,
  /** Where a tap on the widget goes, without the scheme; null: the app. */
  val link: String? = null,
  val reload: PlanReload = PlanReload.Never,
  /** The source the app should prepare. */
  val wish: WidgetSource? = null,
)

object PersonPlanner {
  /** A person widget says "342 photos": it is drawn again at least this often, or when the app writes the shelf. */
  const val AGAIN = 6 * 60 * 60 * 1000L

  /** A birthday this many days ahead or fewer is drawn again at the next midnight: by then it may be close. */
  private const val WATCHED_DAYS = NextBirthday.CLOSE_DAYS

  /** Recent photos beside the face at medium. */
  const val PHOTOS = 2

  /**
   * A person widget of [source] (`person:<id>` or `space-person:<spaceId>:<id>`; any other identity, or none, is not found, never
   * someone else) at [family], at [now] by the calendar of [zone].
   */
  fun plan(source: WidgetSource?, contents: ShelfContents, family: String, now: Long, zone: ZoneId = ZoneId.systemDefault()): PersonPlan {
    val shelf = when (contents) {
      ShelfContents.SignedOut -> return PersonPlan(StatusMessage.SignedOut)
      ShelfContents.Waiting -> return PersonPlan(StatusMessage.PhotosWaiting, wish = source?.takeIf { it.isPersonSource })
      is ShelfContents.Ready -> contents.shelf
    }
    val retry = PlanReload.After(now + WidgetPlanner.RETRY)
    val link = when (source) {
      is WidgetSource.Person -> "people?id=${source.id}"
      is WidgetSource.SpacePerson -> "people?id=${source.person}&space=${source.space}"
      else -> return PersonPlan(StatusMessage.PersonMissing, reload = retry)
    }
    val collection = shelf.collection(source) ?: return PersonPlan(StatusMessage.PersonMissing, reload = retry)
    val facts = shelf.facts[source.identity]
    val recent = facts?.recent ?: return PersonPlan(StatusMessage.PhotosWaiting, wish = source)
    if (recent.isEmpty()) return PersonPlan(StatusMessage.PersonEmpty, reload = retry, wish = source)
    val name = facts.name ?: collection.name
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val coming = facts.birthDate?.let { NextBirthday.of(it, today) }
    val next = coming?.takeIf { it.inDays <= WATCHED_DAYS }?.let { nextMidnight(now, zone) }
    val small = family == WidgetRefresher.SMALL
    val birthday = coming?.takeIf { it.isClose }?.let { if (small) smallWords(it, name, zone) else mediumWords(it, zone) }
    return PersonPlan(
      source = source, name = name, face = facts.face,
      backdrop = recent.first().takeIf { small && birthday == null },
      photos = recent.take(PHOTOS).takeIf { !small },
      countText = facts.count?.takeIf { birthday == null }?.let { WidgetText.of(S.widget_mosaic_photos, "count" to it) },
      newText = facts.addedThisWeek?.takeIf { !small && it > 0 }?.let { WidgetText.of(S.widget_person_new_this_week, "count" to it) },
      birthday = birthday, next = next, link = link,
      reload = PlanReload.After(next ?: (now + AGAIN)), wish = source,
    )
  }

  /** "Mia turns 4", or "Mia's birthday" without a year; "today", "tomorrow", "on Saturday". */
  private fun smallWords(coming: NextBirthday, name: String, zone: ZoneId): PersonBirthday {
    val title = coming.turning?.let { WidgetText.of(S.widget_person_turns, "name" to name, "age" to it) } ?: WidgetText.of(S.birthday_memory_title, "name" to name)
    val whenText = when (coming.inDays) {
      0 -> WidgetText.of(S.widget_person_today)
      1 -> WidgetText.of(S.widget_person_tomorrow)
      else -> WidgetText.of(S.widget_person_on_day, "day" to weekday(coming, zone))
    }
    return PersonBirthday(title = title, whenText = whenText)
  }

  /** "Turns 4 on Saturday", "Turns 4 today", or without a year "Birthday on Saturday". */
  private fun mediumWords(coming: NextBirthday, zone: ZoneId): PersonBirthday {
    val age = coming.turning
    val line = when (coming.inDays) {
      0 -> age?.let { WidgetText.of(S.widget_person_turns_today, "age" to it) } ?: WidgetText.of(S.widget_person_birthday_today)
      1 -> age?.let { WidgetText.of(S.widget_person_turns_tomorrow, "age" to it) } ?: WidgetText.of(S.widget_person_birthday_tomorrow)
      else -> age?.let { WidgetText.of(S.widget_person_turns_on, "age" to it, "day" to weekday(coming, zone)) }
        ?: WidgetText.of(S.widget_person_birthday_on, "day" to weekday(coming, zone))
    }
    return PersonBirthday(line = line)
  }

  private fun weekday(coming: NextBirthday, zone: ZoneId) = WidgetWeekday(coming.on.atStartOfDay(zone).toInstant().toEpochMilli())

  private val WidgetSource.isPersonSource get() = this is WidgetSource.Person || this is WidgetSource.SpacePerson
}

/** The photos a person widget draws. */
internal fun PersonPlan.photoIds(): List<RemoteId> = listOfNotNull(backdrop?.id) + photos.orEmpty().map { it.id }

/** The version of the face picture a shelf's [face] name holds ([ShelfWriter.faceOf]); null: none. */
internal fun faceVersion(face: String): Long? = FACE_VERSION.find(face)?.groupValues?.get(1)?.toLongOrNull()

private val FACE_VERSION = Regex("v(\\d+)\\.jpg$")
