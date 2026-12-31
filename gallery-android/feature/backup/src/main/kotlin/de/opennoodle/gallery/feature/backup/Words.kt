package de.opennoodle.gallery.feature.backup

import android.icu.text.DateFormat
import android.icu.text.RelativeDateTimeFormatter
import android.icu.text.RelativeDateTimeFormatter.Direction
import android.icu.text.RelativeDateTimeFormatter.RelativeUnit
import android.icu.util.Calendar
import android.icu.util.TimeZone
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.Strings
import java.util.Date

/** Moments as people say them, in the app's language. Not thread-safe, as the formatters are not. */
class Moments(private val strings: Strings, private val is24Hour: Boolean) {
  private val locale get() = strings.locale.locale

  /** "just now", "4 minutes ago", "Tuesday, 21:40", "3 November". */
  fun past(at: Long, now: Long): String {
    val minutes = (now - at) / 60_000
    return when {
      // A clock that was set back.
      minutes < 1 -> strings.get(S.backup_time_just_now)
      minutes < 60 -> RelativeDateTimeFormatter.getInstance(locale).format(minutes.toDouble(), Direction.LAST, RelativeUnit.MINUTES)
      now - at < 6 * DAY -> format(if (isSameDay(at, now)) time else "EEEE $time", at)
      else -> day(at, now)
    }
  }

  fun time(at: Long): String = format(time, at)

  fun day(at: Long, now: Long): String = format(if (now - at < 300 * DAY) "dMMMM" else "dMMMMyyyy", at)

  fun dayAndTime(at: Long): String = format("dMMMyyyy $time", at)

  /** "Nov 3, 2026". */
  fun shortDay(at: Long): String = format("dMMMyyyy", at)

  /** "November 2026". */
  fun month(at: Long): String = format("yyyyMMMM", at)

  /** "Tuesday" within the last days, else the date. */
  fun weekday(at: Long, now: Long): String = if (now - at < 6 * DAY) format("EEEE", at) else day(at, now)

  private val time get() = if (is24Hour) "Hm" else "hm"

  // ICU's own default does not follow a phone that travels.
  private val zone = TimeZone.getTimeZone(java.util.TimeZone.getDefault().id)

  private fun format(skeleton: String, at: Long): String = DateFormat.getInstanceForSkeleton(skeleton, locale).apply { timeZone = zone }.format(Date(at))

  private fun isSameDay(a: Long, b: Long): Boolean {
    val first = Calendar.getInstance(zone, locale).apply { timeInMillis = a }
    val second = Calendar.getInstance(zone, locale).apply { timeInMillis = b }
    return first.get(Calendar.YEAR) == second.get(Calendar.YEAR) && first.get(Calendar.DAY_OF_YEAR) == second.get(Calendar.DAY_OF_YEAR)
  }
}

/** The one sentence. */
fun Strings.sentence(said: Said, moments: Moments, now: Long): String = when (said.case) {
  Case.Loading -> ""
  Case.SignedOut, Case.SessionEnded, Case.NoPhotoAccess -> get(S.backup_say_nothing)
  Case.NotSetUp -> get(S.backup_say_never)
  Case.Off -> get(S.backup_say_off)
  Case.NeedsLocation, Case.LocalNetwork -> count(S.backup_say_permission, said.count)
  Case.NothingChosen -> get(S.backup_say_no_album)
  Case.DeviceFull -> get(S.backup_say_phone_full)
  Case.NewNetwork -> get(S.backup_say_new_network)
  Case.Away -> get(S.backup_say_away)
  Case.AwayWaiting -> count(S.backup_say_away_waiting, said.count)
  Case.AwaySince -> get(S.backup_say_away_since, "day" to moments.weekday(said.since ?: now, now))
  Case.AwayDone -> get(S.backup_say_away_done, "time" to moments.past(said.since ?: now, now))
  Case.WrongServer -> get(S.connect_other_server)
  Case.CannotRead -> get(S.backup_say_cannot_read)
  Case.Checking -> get(S.backup_say_checking)
  Case.Looking -> get(S.backup_say_looking)
  Case.IndexFailed -> get(S.backup_say_index_failed)
  Case.ServerTrouble -> get(S.backup_say_trouble)
  Case.QuotaFull -> count(S.backup_say_quota, said.count)
  Case.Paused -> get(S.backup_paused_until, "time" to moments.time(said.since ?: now))
  Case.Unmetered, Case.PartUnmetered -> count(S.backup_say_unmetered, said.count)
  Case.Charger -> count(S.backup_say_charger, said.count)
  Case.Battery -> count(S.backup_say_battery, said.count)
  Case.Stale -> get(S.backup_say_stale, "days" to ((now - (said.since ?: now)) / DAY).toInt())
  Case.Uploading -> count(S.backup_say_uploading, said.count)
  Case.Preparing -> count(S.backup_say_preparing, said.count)
  Case.Queued -> count(S.backup_say_queued, said.count)
  Case.Unread -> count(S.backup_say_unread, said.count)
  Case.Confirming -> count(S.backup_say_confirming, said.count)
  Case.Failed -> count(S.backup_say_failed, said.count)
  Case.NeedsAttention -> count(S.backup_say_attention, said.count)
  Case.Trashed -> count(S.backup_say_trashed, said.count)
  Case.Empty -> get(S.backup_say_empty)
  Case.OnlyPicked -> count(if (said.kept > 0) S.backup_say_some_picked else S.backup_say_only_picked, said.count)
  Case.Some -> count(S.backup_say_some, said.count)
  Case.Kept -> count(S.backup_say_kept, said.count)
  Case.Done -> count(S.backup_say_done, said.count)
}

/** How far back the backup is. */
fun Strings.reach(reach: Reach, moments: Moments): String = when (reach) {
  is Reach.Working -> get(S.backup_reach_now, "month" to moments.month(reach.at))
  is Reach.Next -> get(S.backup_reach_next, "month" to moments.month(reach.at))
}

/** One line of why. Null where the sentence says it all. */
fun Strings.detail(said: Said, moments: Moments, now: Long, carriesOn: Boolean): String? = when (said.case) {
  Case.Loading, Case.Looking -> null
  Case.SignedOut -> get(S.backup_detail_signed_out)
  Case.SessionEnded -> get(S.backup_detail_session_ended)
  Case.NoPhotoAccess -> get(S.backup_detail_no_access)
  Case.NotSetUp -> get(S.backup_detail_never)
  Case.Off -> when {
    said.count > 0 -> count(S.backup_detail_off_waiting, said.count)
    said.known && said.safe > 0 -> get(S.backup_detail_off_done)
    else -> get(S.backup_detail_never)
  }
  Case.NeedsLocation -> get(S.backup_detail_location)
  Case.LocalNetwork -> get(S.backup_detail_local_network)
  Case.NothingChosen -> get(S.backup_detail_no_album)
  Case.DeviceFull -> get(S.backup_detail_phone_full)
  Case.NewNetwork -> get(S.backup_detail_new_network)
  Case.Away, Case.AwayWaiting ->
    if (said.since == null) get(S.backup_detail_away) else get(S.backup_detail_away_contact, "time" to moments.past(said.since, now))
  Case.AwaySince -> count(S.backup_detail_waiting, said.count) + " " + get(S.backup_detail_away)
  Case.AwayDone -> get(S.backup_detail_away_done)
  Case.WrongServer -> get(S.backup_detail_wrong_server)
  Case.CannotRead -> get(S.backup_detail_cannot_read)
  Case.Checking -> get(S.backup_detail_checking)
  Case.IndexFailed -> get(S.backup_detail_index_failed)
  Case.ServerTrouble -> count(S.backup_detail_waiting, said.count) + " " + get(S.backup_detail_retry)
  Case.QuotaFull -> get(S.backup_detail_quota)
  Case.Paused -> count(S.backup_detail_waiting, said.count)
  Case.Unmetered -> get(S.backup_detail_unmetered)
  Case.PartUnmetered -> get(S.backup_detail_part_unmetered)
  Case.Charger -> get(S.backup_detail_charger)
  Case.Battery -> get(S.backup_detail_battery)
  Case.Stale -> said.cause?.let { sentence(said.copy(case = it), moments, now) }
  Case.Uploading -> get(if (carriesOn) S.backup_detail_carries_on else S.backup_detail_keep_open)
  Case.Preparing -> get(S.backup_detail_preparing)
  Case.Queued -> get(S.backup_detail_queued)
  Case.Unread -> get(S.backup_detail_unread)
  Case.Confirming -> get(S.backup_detail_confirming)
  Case.Failed, Case.NeedsAttention -> count(S.backup_detail_safe, said.safe)
  Case.Trashed -> get(S.backup_detail_trashed) + " " + count(S.backup_detail_safe, said.safe)
  Case.Empty -> get(S.backup_detail_empty)
  Case.OnlyPicked -> get(S.backup_detail_only_picked)
  Case.Kept -> get(S.backup_lead_kept)
  Case.Some -> listOfNotNull(
    if (said.kept > 0) count(S.backup_detail_kept, said.kept) else null, if (said.leftOut > 0) count(S.backup_detail_left_out, said.leftOut) else null,
    if (said.keptOff > 0) count(S.backup_detail_kept_off, said.keptOff) else null,
    if (said.cardOut) get(S.backup_problem_card_text) else null,
  ).joinToString(" ")
  Case.Done -> said.since?.let { get(S.backup_detail_checked, "time" to moments.past(it, now)) }
}

private fun Strings.count(key: StringKey, count: Int) = get(key, "count" to count)

internal val Remedy.label: StringKey
  get() = when (this) {
    Remedy.TurnOn -> S.backup_turn_on
    Remedy.ChooseAlbums -> S.backup_choose
    Remedy.Options -> S.backup_options
    Remedy.SeeFailed -> S.backup_see_why
    Remedy.SeeAttention, Remedy.SeeTrash -> S.backup_look
    Remedy.TryNow -> S.backup_try_now
    Remedy.BackUpNow -> S.backup_now
    Remedy.Resume -> S.backup_go_on
  }

/** Title, text and button of a problem's card; no button where nothing can be done here. */
internal class ProblemWords(val title: StringKey, val text: StringKey, val button: StringKey?)

internal val Problem.words: ProblemWords
  get() = when (this) {
    Problem.SignedOut -> ProblemWords(S.backup_detail_signed_out, S.backup_problem_signed_out_text, S.login)
    Problem.NoPhotos -> ProblemWords(S.backup_problem_no_photos, S.backup_problem_no_photos_text, S.backup_allow_photos)
    Problem.Location -> ProblemWords(S.backup_problem_location, S.backup_detail_location, S.backup_allow_location)
    Problem.StorageFull -> ProblemWords(S.backup_say_phone_full, S.backup_problem_storage_text, S.backup_open_storage)
    Problem.LocalNetwork -> ProblemWords(S.backup_problem_local_network, S.backup_problem_local_network_text, S.backup_open_permissions)
    Problem.NewNetwork -> ProblemWords(S.backup_say_new_network, S.backup_problem_new_network_text, S.connect_approve_network)
    Problem.WrongServer -> ProblemWords(S.connect_other_server, S.backup_problem_wrong_server_text, null)
    Problem.Server -> ProblemWords(S.backup_problem_server, S.backup_problem_server_text, S.backup_try_now)
    Problem.UpdateApp -> ProblemWords(S.backup_problem_update, S.backup_problem_update_text, S.backup_get_update)
    Problem.Quota -> ProblemWords(S.backup_problem_quota, S.backup_problem_quota_text, S.backup_see_storage)
    Problem.OnlyPicked -> ProblemWords(S.backup_problem_picked, S.backup_problem_picked_text, S.backup_allow_all_photos)
    Problem.HeldPart -> ProblemWords(S.backup_say_cannot_read, S.backup_problem_held_text, S.backup_get_update)
    Problem.Index -> ProblemWords(S.backup_say_index_failed, S.backup_detail_index_failed, S.backup_try_now)
    Problem.CardOut -> ProblemWords(S.backup_problem_card, S.backup_problem_card_text, null)
    Problem.Interrupted -> ProblemWords(S.backup_problem_interrupted, S.backup_problem_interrupted_text, S.backup_understood)
    Problem.Battery -> ProblemWords(S.backup_problem_battery, S.backup_problem_battery_text, S.backup_open_battery)
    Problem.Standby -> ProblemWords(S.backup_problem_standby, S.backup_problem_standby_text, S.backup_open_battery)
    Problem.Hibernation -> ProblemWords(S.backup_problem_hibernation, S.backup_problem_hibernation_text, S.backup_keep_awake)
    Problem.Notifications -> ProblemWords(S.backup_problem_notifications, S.backup_problem_notifications_text, S.backup_allow_notifications)
  }
