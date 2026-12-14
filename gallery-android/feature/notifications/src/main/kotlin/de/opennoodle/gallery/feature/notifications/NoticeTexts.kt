package de.opennoodle.gallery.feature.notifications

import de.opennoodle.gallery.core.rest.notifications.Notice
import de.opennoodle.gallery.core.rest.notifications.NoticeTarget
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings

/** What a notification says, and what a locked screen shows of it instead. */
data class NoticeText(val title: String, val text: String, val publicTitle: String)

/**
 * In the app's language, from the rows' data; the server's English where a name is missing. Never a file's name, and nothing of a
 * person or a space in [NoticeText.publicTitle].
 */
fun Strings.noticeText(notice: Notice): NoticeText {
  val rows = notice.rows.sortedByDescending { it.createdAt }
  val newest = rows.firstOrNull()
  if (notice.summary || newest == null) {
    return NoticeText(get(S.notifications), get(S.notify_summary, "count" to notice.rows.size), get(S.notifications))
  }
  return when (val target = newest.target) {
    is NoticeTarget.SpaceAssets -> {
      val spaces = rows.mapNotNull { it.target as? NoticeTarget.SpaceAssets }
      val names = spaces.flatMap { it.actorNames }.filter { it.isNotBlank() }.distinct()
      val count = spaces.sumOf { it.count }
      val others = maxOf(names.size, spaces.maxOf { it.actorCount }) - 1
      val text = when {
        names.isEmpty() || target.spaceName.isBlank() -> newest.title
        others <= 0 -> get(S.notify_space_new_assets, "actor" to names.first(), "count" to count, "space" to target.spaceName)
        else -> get(S.notify_space_new_assets_many, "actor" to names.first(), "others" to others, "count" to count, "space" to target.spaceName)
      }
      NoticeText(target.spaceName.ifBlank { get(S.notify_kind_space_new_assets) }, text, get(S.notify_public_space))
    }
    is NoticeTarget.Invite -> {
      val text = if (target.inviterName.isBlank() || target.spaceName.isBlank()) newest.title
      else get(S.notify_space_invite, "inviter" to target.inviterName, "space" to target.spaceName)
      NoticeText(target.spaceName.ifBlank { get(S.notify_kind_space_invite) }, text, get(S.notify_public_invite))
    }
    is NoticeTarget.Memory -> {
      val years = target.yearsAgo
      val text = when {
        target.memoryType == "birthday" -> get(S.notify_memory_birthday, "count" to target.assetCount)
        years != null && years > 0 -> get(S.notify_memory_years_ago, "years" to years, "count" to target.assetCount)
        else -> get(S.notify_memory_generic)
      }
      NoticeText(get(S.notify_kind_memory), text, get(S.notify_public_memory))
    }
    is NoticeTarget.Cleanup -> NoticeText(get(S.cleanup), get(S.notify_cleanup, "count" to target.newCount), get(S.notify_public_cleanup))
  }
}
