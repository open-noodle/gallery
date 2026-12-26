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
  /** The look the colours are, until one of them is moved by hand. */
  val look: AppliedLook? = null,
  /** Reset: what the server holds goes, also values this app does not know. */
  val cleared: Boolean = false,
  /** What is drawn on the photo, the lowest first. */
  val marks: List<MarkupMark> = emptyList(),
) {
  fun turned(quarters: Int) = copy(
    transform = transform.copy(orientation = transform.orientation.turned(quarters)),
    ratio = if (quarters % 2 != 0) ratio.turned else ratio,
  )

  fun flippedHorizontally() = copy(transform = transform.copy(orientation = transform.orientation.flippedHorizontally()))

  fun flippedVertically() = copy(transform = transform.copy(orientation = transform.orientation.flippedVertically()))

  fun cropped(crop: CropBox) = copy(transform = transform.copy(crop = crop))

  /** A box drawn over the photo is held to no shape. */
  fun boxed(crop: CropBox) = cropped(crop).copy(ratio = CropRatio.Free)

  /** Colours moved by hand, straightened as before: they are no look any more. */
  fun coloured(to: Adjust) = copy(adjust = adjust.coloursOf(to), look = null)

  /** A look takes the place of the other colours; null is the photo's own. A negative stays inverted. */
  fun looking(to: AppliedLook?) =
    copy(adjust = adjust.coloursOf(to?.look?.adjust(to.strength, adjust.invert) ?: Adjust(invert = adjust.invert)), look = to)

  /** A portrait changed; the first change needs something to stay sharp, which [aim] finds. */
  fun portrayed(aim: PortraitAim?, change: (Portrait) -> Portrait): EditDraft {
    val now = adjust.portrait
    return copy(adjust = adjust.portrayed(change(if (now.isActive || aim == null) now else now.aimed(aim))))
  }

  /** What is seen at ([x], [y]) of the whole photo, from 0 to 1 each, stays sharp and gets the light. The photo is [size]. */
  fun focused(x: Double, y: Double, size: PhotoSize, depth: DepthMap, aim: PortraitAim?): EditDraft {
    val (turnedX, turnedY) = transform.orientation.unedited(x, y)
    val (takenX, takenY) = Straighten.undo(turnedX, turnedY, size.width.toDouble(), size.height.toDouble(), adjust.straighten)
    val lightX = takenX.coerceIn(0.0, 1.0)
    val lightY = takenY.coerceIn(0.0, 1.0)
    return portrayed(aim) {
      it.copy(blur = if (it.isActive) it.blur else Portrait.FIRST_BLUR, focus = depth.near(lightX, lightY), lightX = lightX, lightY = lightY)
    }
  }

  /** The photo in its own colours, turned from a negative or not. */
  val isOriginal: Boolean get() = adjust.colours() == Adjust(invert = adjust.invert)

  /** Nothing would be changed on the original. */
  val isUntouched: Boolean get() = transform.isNone && adjust.isNeutral && marks.isEmpty() && trim?.isWhole != false

  /** Straightened by [degrees] as the photo is seen, clockwise: a mirrored one turns the other way than the original that is stored turned. */
  fun straightened(degrees: Double) = copy(adjust = adjust.copy(straighten = webRound(degrees * 10) / 10 * sign + 0.0))

  val shownDegrees: Double get() = adjust.straighten * sign + 0.0

  private val sign: Int get() = if (transform.orientation.mirrored) -1 else 1

  /** As the photo was before any edit, the trim's length kept. */
  fun reset() = EditDraft(trim = trim?.whole(), cleared = true)

  /** Without a text that is still being typed and has no word. */
  val seenMarks: List<MarkupMark> get() = marks.filter { it.isSeen }

  /** Writing stands upright on the turned and straightened photo, so a turn draws it anew. */
  fun drawsAnew(other: EditDraft): Boolean =
    seenMarks != other.marks || marks.isNotEmpty() && (transform.orientation != other.transform.orientation || adjust.straighten != other.adjust.straighten)

  /** The frame a drawing is made in, with the photo [width] units wide. */
  fun markupView(width: Double, height: Double) = MarkupView(width, height, adjust.straighten, transform.orientation)

  /** What the crop keeps of that frame, which is mirrored already. */
  fun keptOf(view: MarkupView): MarkupBox {
    val crop = transform.crop
    val left = if (view.mirrorsAcross) 1 - crop.right else crop.left
    return MarkupBox(left * view.width, crop.top * view.height, crop.width * view.width, crop.height * view.height)
  }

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
 * becomes one step when it is [settled], so a whole drag is undone at once. At most [LIMIT] steps are kept, and always the photo as
 * it was opened.
 */
@Serializable
data class EditHistory(
  val present: EditDraft,
  /** The first is what was opened. */
  val past: List<EditDraft> = emptyList(),
  val future: List<EditDraft> = emptyList(),
  /** What was shown when the finger came down. */
  val before: EditDraft? = null,
  /** The last one that was let go, which says what the oldest kept step was. */
  val dropped: EditDraft? = null,
) {
  val canUndo: Boolean get() = past.isNotEmpty() || before != null && before != present
  val canRedo: Boolean get() = future.isNotEmpty()

  /** Everything the History list goes through, the photo as it was opened first; [position] is the one that is shown. */
  val drafts: List<EditDraft> get() = past + present + future
  val position: Int get() = past.size

  /** What each of [drafts] was made by; null for the one that was opened. */
  val steps: List<EditStep?>
    get() = drafts.let { all -> all.indices.map { if (it == 0) null else EditStep.of(if (it == 1) dropped ?: all[0] else all[it - 1], all[it]) } }

  fun changed(to: EditDraft): EditHistory = settled().let { if (to == it.present) it else it.after(it.present, to, emptyList()) }

  fun moving(to: EditDraft): EditHistory = copy(present = to, before = before ?: present, future = if (to == present) future else emptyList())

  /** Something was drawn: shown, and one step once nothing of it [isOpen] any more. */
  fun drawn(marks: List<MarkupMark>, isOpen: Boolean): EditHistory = moving(present.copy(marks = marks)).let { if (isOpen) it else it.settled() }

  fun settled(): EditHistory {
    val start = before ?: return this
    return if (start == present) copy(before = null) else after(start, present, future)
  }

  private fun after(step: EditDraft, to: EditDraft, future: List<EditDraft>): EditHistory {
    val all = past + step
    return if (all.size > LIMIT) EditHistory(to, all.take(1) + all.drop(2), future, dropped = all[1])
    else EditHistory(to, all, future, dropped = dropped.takeIf { past.isNotEmpty() })
  }

  fun undo(): EditHistory = settled().let { it.jump(it.position - 1) }

  fun redo(): EditHistory = settled().let { it.jump(it.position + 1) }

  /** Shows the draft at [index] of [drafts]; every other one stays. */
  fun jump(index: Int): EditHistory {
    val now = settled()
    val all = now.drafts
    return if (index in all.indices) now.copy(present = all[index], past = all.take(index), future = all.drop(index + 1)) else now
  }

  /** With half as many steps, the newest ones. */
  fun halved(): EditHistory {
    val most = past.size / 2
    return copy(
      past = if (most == 0) emptyList() else past.take(1) + past.takeLast(most - 1), future = future.take(future.size / 2),
      dropped = if (most == 0) null else past[past.size - most],
    )
  }

  companion object {
    const val LIMIT = 50
  }
}
