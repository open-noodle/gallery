package de.opennoodle.gallery.feature.actions

import androidx.compose.ui.graphics.vector.ImageVector
import de.opennoodle.gallery.core.api.ActionVerb
import de.opennoodle.gallery.core.api.Eligibility
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.Strings

/** How an action looks on the bar and in the sheet. */
internal class Face(val label: StringKey, val icon: ImageVector, val group: Int)

internal val Eligibility.verb: ActionVerb?
  get() = when (this) {
    is Eligibility.Enabled -> verb
    is Eligibility.Disabled -> verb
    Eligibility.Hidden -> null
  }

/** [Face.group] 0 is on the bar, as in the prototype; the others are rows of the sheet, in their order. */
internal fun faceOf(verb: ActionVerb): Face = when (verb) {
  ActionVerb.Share -> Face(S.share, ActionIcons.Share, 0)
  ActionVerb.AddTo, ActionVerb.AddToAlbum -> Face(S.add_to, ActionIcons.AddTo, 0)
  ActionVerb.Favorite -> Face(S.favorite, ActionIcons.Favorite, 0)
  ActionVerb.Unfavorite -> Face(S.unfavorite, ActionIcons.Unfavorite, 0)
  ActionVerb.Trash -> Face(S.trash, ActionIcons.Trash, 0)
  ActionVerb.DeleteForever -> Face(S.delete_permanently, ActionIcons.DeleteForever, 0)
  // Files of this phone go to its trash, which keeps them 30 days.
  ActionVerb.DeleteFromDevice -> Face(S.delete, ActionIcons.Trash, 0)
  ActionVerb.Restore -> Face(S.restore, ActionIcons.Restore, 0)
  ActionVerb.Unlock -> Face(S.remove_from_locked_folder, ActionIcons.Unlock, 0)
  ActionVerb.ShareLink -> Face(S.share_link, ActionIcons.Link, 1)
  ActionVerb.Download -> Face(S.download, ActionIcons.Download, 1)
  ActionVerb.Slideshow -> Face(S.slideshow, Icons.Slideshow, 1)
  ActionVerb.Upload -> Face(S.upload, ActionIcons.Upload, 1)
  ActionVerb.SetAlbumCover -> Face(S.set_as_album_cover, ActionIcons.Cover, 2)
  ActionVerb.Stack -> Face(S.stack, ActionIcons.Stack, 2)
  ActionVerb.Unstack -> Face(S.unstack, ActionIcons.Unstack, 2)
  ActionVerb.Tag -> Face(S.tag, ActionIcons.Tag, 2)
  ActionVerb.EditDateTime -> Face(S.control_bottom_app_bar_edit_time, ActionIcons.Date, 2)
  ActionVerb.EditLocation -> Face(S.control_bottom_app_bar_edit_location, ActionIcons.Location, 2)
  ActionVerb.Rotate -> Face(S.rotate, ActionIcons.Rotate, 2)
  ActionVerb.CreateCollage -> Face(S.create_collage, ActionIcons.Collage, 2)
  ActionVerb.CreateFilm -> Face(S.create_film, ActionIcons.Film, 2)
  ActionVerb.Archive -> Face(S.archive, ActionIcons.Archive, 3)
  ActionVerb.Unarchive -> Face(S.unarchive, ActionIcons.Unarchive, 3)
  ActionVerb.Lock -> Face(S.move_to_locked_folder, ActionIcons.Lock, 3)
  ActionVerb.RemoveFromSpaces, ActionVerb.RemoveFromSpace -> Face(S.remove_from_space, ActionIcons.Spaces, 3)
  ActionVerb.RemoveFromAlbum -> Face(S.remove_from_album, ActionIcons.Remove, 3)
  ActionVerb.RemoveDeviceCopy -> Face(S.control_bottom_app_bar_delete_from_local, ActionIcons.Remove, 4)
  ActionVerb.Troubleshoot -> Face(S.troubleshoot, ActionIcons.Troubleshoot, 4)
}

/** What is said, whole: the reason too. Server text goes through [ServerText]. */
internal fun Strings.say(message: ActionMessage): String = when (message) {
  is ActionMessage.Changed -> listOfNotNull(
    "${done(message.verb, message.count)}.",
    message.copiesStay.takeIf { it > 0 }?.let { get(S.actions_device_copies_stay, "count" to it) },
    message.failed.takeIf { it > 0 }?.let { "${get(S.locked_folder_action_failed, "count" to it)}. ${reason(message.reason)}" },
  ).joinToString(" ")
  is ActionMessage.NotChanged -> "${get(S.locked_folder_action_failed, "count" to message.count)}. ${reason(message.reason)}"
  ActionMessage.Offline -> get(S.backup_verify_offline)
  is ActionMessage.DeviceDeleted -> listOfNotNull(
    message.deleted.takeIf { it > 0 }?.let { get(S.actions_device_deleted, "count" to it) },
    message.kept.takeIf { it > 0 || message.deleted == 0 }?.let { get(S.actions_device_kept, "count" to maxOf(it, 1)) },
  ).joinToString(", ")
  is ActionMessage.ShareFailed -> "${get(S.actions_share_failed, "count" to message.count)}. ${reason(message.reason)}"
  is ActionMessage.Downloading -> listOfNotNull(
    message.count.takeIf { it > 0 }?.let { get(S.actions_downloading, "count" to it) },
    message.alreadyHere.takeIf { it > 0 }?.let { get(S.actions_already_here, "count" to it) },
  ).joinToString(". ")
  is ActionMessage.Downloaded -> {
    val result = message.result
    val missing = result.failed
    if (missing == 0) get(S.download_complete) else "${get(S.actions_not_saved, "count" to missing)}. ${reason(result.error)}"
  }
  is ActionMessage.Uploading -> get(S.actions_uploading, "count" to message.count)
}

private fun Strings.done(verb: ActionVerb, count: Int): String = when (verb) {
  ActionVerb.Favorite -> get(S.favorite_action_prompt, "count" to count)
  ActionVerb.Unfavorite -> get(S.unfavorite_action_prompt, "count" to count)
  ActionVerb.Archive -> get(S.archive_action_prompt, "count" to count)
  ActionVerb.Unarchive -> get(S.unarchive_action_prompt, "count" to count)
  ActionVerb.Trash -> get(S.trash_action_prompt, "count" to count)
  ActionVerb.DeleteForever -> get(S.delete_permanently_action_prompt, "count" to count)
  ActionVerb.Restore -> get(S.assets_restored_count, "count" to count)
  ActionVerb.Stack -> get(S.stacked_assets_count, "count" to count)
  ActionVerb.Unstack -> get(S.unstacked_assets_count, "count" to count)
  ActionVerb.Rotate -> get(S.rotated_count, "count" to count)
  else -> get(faceOf(verb).label)
}

/** Why, in a sentence. Nothing that is ours to fix is named. */
internal fun Strings.reason(error: AppError?): String = when (error) {
  AppError.Offline, AppError.Unreachable, AppError.LocalNetworkNotAllowed, AppError.UnverifiedNetwork -> get(S.backup_verify_offline)
  AppError.Forbidden, AppError.Unauthorized -> get(S.actions_reason_forbidden)
  AppError.Gone -> get(S.actions_reason_gone)
  AppError.Unsupported -> get(S.actions_reason_unsupported)
  AppError.DeviceFull -> get(S.actions_reason_device_full)
  is AppError.Validation -> ServerText.lines(error.message)?.takeIf { it.isNotBlank() } ?: get(S.backup_why_failed_text)
  AppError.Quota, is AppError.Bug, null -> get(S.backup_why_failed_text)
}
