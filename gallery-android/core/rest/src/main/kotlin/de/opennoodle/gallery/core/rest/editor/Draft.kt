package de.opennoodle.gallery.core.rest.editor

import kotlinx.serialization.Serializable

/** Everything the editor changes of one photo: what it shows while open, saved only when the user says so. */
@Serializable
data class EditDraft(
  val transform: TransformEdits = TransformEdits(),
  val ratio: CropRatio = CropRatio.Free,
  val adjust: Adjust = Adjust.Neutral,
  /** Of a video; null for a photo. */
  val trim: Trim? = null,
) {
  fun turned(quarters: Int) = copy(
    transform = transform.copy(orientation = transform.orientation.turned(quarters)),
    ratio = if (quarters % 2 != 0) ratio.turned else ratio,
  )

  fun flippedHorizontally() = copy(transform = transform.copy(orientation = transform.orientation.flippedHorizontally()))

  fun flippedVertically() = copy(transform = transform.copy(orientation = transform.orientation.flippedVertically()))

  fun cropped(crop: CropBox) = copy(transform = transform.copy(crop = crop))

  /** As the photo was before any edit, the trim's length kept. */
  fun reset() = EditDraft(trim = trim?.whole())

  /** Whether saving this over [other] would change anything on the server, in [size]. */
  fun differsFrom(other: EditDraft, size: PhotoSize?): Boolean =
    transformDiffers(other, size) || adjust != other.adjust || trimDiffers(other)

  fun transformDiffers(other: EditDraft, size: PhotoSize?): Boolean =
    if (size == null) transform != other.transform else transform.actions(size) != other.transform.actions(size)

  fun trimDiffers(other: EditDraft): Boolean {
    val mine = trim?.takeIf { !it.isWhole }
    val theirs = other.trim?.takeIf { !it.isWhole }
    return mine?.startMs != theirs?.startMs || mine?.endMs != theirs?.endMs
  }
}

/**
 * Undo and redo within one opening of the editor. A change that is still under a finger ([moving]) replaces what is shown and
 * becomes one step when it is [settled], so a whole drag is undone at once. At most [LIMIT] steps are kept.
 */
@Serializable
data class EditHistory(
  val present: EditDraft,
  val past: List<EditDraft> = emptyList(),
  val future: List<EditDraft> = emptyList(),
  /** What was shown when the finger came down. */
  val before: EditDraft? = null,
) {
  val canUndo: Boolean get() = past.isNotEmpty() || before != null && before != present
  val canRedo: Boolean get() = future.isNotEmpty()

  fun changed(to: EditDraft): EditHistory = settled().let { if (to == it.present) it else EditHistory(to, (it.past + it.present).takeLast(LIMIT)) }

  fun moving(to: EditDraft): EditHistory = copy(present = to, before = before ?: present, future = if (to == present) future else emptyList())

  fun settled(): EditHistory {
    val start = before ?: return this
    return if (start == present) copy(before = null) else EditHistory(present, (past + start).takeLast(LIMIT), future)
  }

  fun undo(): EditHistory {
    val now = settled()
    val back = now.past.lastOrNull() ?: return now
    return EditHistory(back, now.past.dropLast(1), listOf(now.present) + now.future)
  }

  fun redo(): EditHistory {
    val now = settled()
    val next = now.future.firstOrNull() ?: return now
    return EditHistory(next, now.past + now.present, now.future.drop(1))
  }

  companion object {
    const val LIMIT = 50
  }
}
