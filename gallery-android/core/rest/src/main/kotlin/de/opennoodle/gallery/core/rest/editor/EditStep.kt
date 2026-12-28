package de.opennoodle.gallery.core.rest.editor

/** What was done between two drafts, for the History list. `fixtures/edit_steps` holds both apps to the same names. */
sealed interface EditStep {
  data object Reset : EditStep
  data object Auto : EditStep

  /** The photo in its own colours again. */
  data object Original : EditStep
  data class Looked(val look: AppliedLook) : EditStep
  data class Amounted(val amount: Amount, val value: Double) : EditStep
  data object Inverted : EditStep

  /** [degrees] as the photo is seen, clockwise. */
  data class Straightened(val degrees: Double) : EditStep
  data class Rotated(val clockwise: Boolean) : EditStep
  data class Flipped(val horizontally: Boolean) : EditStep
  data class Cropped(val ratio: CropRatio) : EditStep
  data object Trimmed : EditStep
  data class Marked(val kind: MarkupKind) : EditStep
  data object Sticker : EditStep
  data object MarkChanged : EditStep
  data object MarkErased : EditStep
  data class Lit(val light: PortraitLight) : EditStep
  data class LightStrength(val value: Double) : EditStep
  data class Blurred(val value: Double) : EditStep
  data class Backdrop(val value: Double) : EditStep
  data class Focused(val value: Double) : EditStep

  companion object {
    fun of(old: EditDraft, new: EditDraft): EditStep {
      val moved = Amount.entries.filter { old.adjust[it] != new.adjust[it] }
      val before = old.transform.orientation
      val turn = new.transform.orientation
      return when {
        new.cleared && new.isUntouched && (!old.cleared || parts(old, new) + (moved.size - 1).coerceAtLeast(0) > 1) -> Reset
        old.marks != new.marks -> drawn(old.marks, new.marks)
        new.look != null && new.look != old.look -> Looked(new.look)
        moved.size == 1 && (old.look == null || new.look != null || !new.isOriginal) -> Amounted(moved.single(), new.adjust[moved.single()])
        // Also the same colours, which are no look any more.
        moved.isNotEmpty() || old.look != new.look -> if (new.isOriginal) Original else Auto
        old.adjust.invert != new.adjust.invert -> Inverted
        old.adjust.straighten != new.adjust.straighten -> Straightened(new.shownDegrees)
        old.adjust.portrait != new.adjust.portrait -> portrayed(old.adjust.portrait, new.adjust.portrait)
        before != turn -> when (turn) {
          before.turned(1) -> Rotated(clockwise = true)
          before.turned(3) -> Rotated(clockwise = false)
          else -> Flipped(horizontally = turn == before.flippedHorizontally())
        }
        old.transform != new.transform || old.ratio != new.ratio -> Cropped(new.ratio)
        else -> Trimmed
      }
    }

    /** How many kinds of things are different. */
    private fun parts(old: EditDraft, new: EditDraft): Int {
      val a = old.adjust
      val b = new.adjust
      return listOf(
        old.marks != new.marks, a.colours() != b.colours(), a.straighten != b.straighten, a.portrait != b.portrait,
        old.transform != new.transform || old.ratio != new.ratio, old.trim != new.trim,
      ).count { it }
    }

    private fun lens(marks: List<MarkupMark>) = marks.lastOrNull { it.kind == MarkupKind.Lens }?.lens

    private fun drawn(old: List<MarkupMark>, new: List<MarkupMark>): EditStep = when {
      // Another lens takes the place of the last one.
      lens(new).let { it != null && it != lens(old) } -> Marked(MarkupKind.Lens)
      new.size < old.size -> MarkErased
      new.size == old.size -> MarkChanged
      else -> new.last().let { if (it.isSticker || it.kind == MarkupKind.Picture) Sticker else Marked(it.kind) }
    }

    /** The first change also aims it, which is not what was chosen. */
    private fun portrayed(old: Portrait, new: Portrait): EditStep = when {
      old.light != new.light -> Lit(new.light)
      old.lightStrength != new.lightStrength -> LightStrength(new.lightStrength)
      old.blur != new.blur -> Blurred(new.blur)
      old.backdrop != new.backdrop -> Backdrop(new.backdrop)
      else -> Focused(new.focus)
    }
  }
}
