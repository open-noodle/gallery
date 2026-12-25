package de.opennoodle.gallery.ui.editing

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.opennoodle.gallery.core.rest.editor.LensId
import de.opennoodle.gallery.core.rest.editor.MarkupBox
import de.opennoodle.gallery.core.rest.editor.MarkupCanvas
import de.opennoodle.gallery.core.rest.editor.MarkupDraft
import de.opennoodle.gallery.core.rest.editor.MarkupKind
import de.opennoodle.gallery.core.rest.editor.MarkupMark
import de.opennoodle.gallery.core.rest.editor.MarkupTool
import de.opennoodle.gallery.core.rest.editor.MarkupView
import de.opennoodle.gallery.core.rest.editor.Signature
import de.opennoodle.gallery.core.rest.editor.StickerCalls
import de.opennoodle.gallery.core.rest.editor.StickerMemory

/** What is drawn on: a photo in the editor, or the page of a collage. It keeps what is drawn, and the way back. */
interface MarkupPage {
  val marks: List<MarkupMark>

  /** While [isOpen], everything that follows is one step back. */
  fun draw(marks: List<MarkupMark>, isOpen: Boolean)

  /** The frame that is drawn in, and the part of it that is seen: what is added goes in the middle of that. Null: nothing can be added now. */
  val place: Pair<MarkupView, MarkupBox>?

  /** It shows the pixels of one photo. */
  val hasMagnifier: Boolean
}

/** What this device remembers for the drawing tools. */
interface MarkupKept {
  /** The one that was last drawn on this device, by whoever is signed in. */
  var signature: Signature?
  var stickers: StickerMemory

  /** The stickers this person uploaded; null where no server is asked. */
  val own: StickerCalls? get() = null
}

/** The tools of Markup over a page: what it holds is what they change. */
@Stable
class MarkupDesk(private val page: MarkupPage, private val kept: MarkupKept) {
  private var held by mutableStateOf(MarkupDraft())

  /** After undo, redo or a reset, what those left. */
  val draft: MarkupDraft get() = held.showing(page.marks)

  /** What Add offers. */
  val added: List<MarkupKind> = MarkupDraft.ADDED.filter { it != MarkupKind.Magnifier || page.hasMagnifier }

  val own: OwnStickers? = kept.own?.let(::OwnStickers)

  var stickers: StickerMemory
    get() = kept.stickers
    set(value) { kept.stickers = value }

  fun change(by: (MarkupDraft) -> MarkupDraft) {
    val now = draft
    val next = by(now)
    held = next
    if (next.marks != now.marks || next.isOpen != now.isOpen) page.draw(next.marks, next.isOpen)
  }

  /** Ends typing, which is a step of its own. */
  fun finish() = change(MarkupDraft::finishText)

  /** Something else than typing. */
  fun act(by: (MarkupDraft) -> MarkupDraft) {
    finish()
    change(by)
  }

  private fun put(by: MarkupDraft.(MarkupBox, MarkupCanvas) -> MarkupDraft) {
    val (view, region) = page.place ?: return
    act { it.by(region, MarkupDrawing.canvas(view)) }
  }

  /** A signature is the one of this device, or is drawn first. */
  fun add(kind: MarkupKind, words: String = "") = put { region, canvas -> add(kind, region, canvas, words, if (kind == MarkupKind.Signature) kept.signature else null) }

  /** Puts an emoji on it, and remembers that it was used. */
  fun add(sticker: String) {
    put { region, canvas -> add(sticker, region, canvas) }
    stickers = stickers.used(sticker)
  }

  /** Puts an uploaded one on it. */
  fun addPicture(id: String) = put { region, canvas -> addPicture(id, region, canvas) }

  /** The ids of the uploaded stickers on the page that cannot be drawn yet: after the process ended they are fetched again. */
  val missing: List<String> get() = page.marks.mapNotNull { it.picture }.distinct().filter { StickerPictures[it] == null }

  // Lenses

  /** One lens on [faces]; null takes it away. */
  fun choose(lens: LensId?, faces: List<List<Double>>, text: String) = put { region, canvas -> choose(lens, faces, text, region, canvas) }

  /** Fingers move lenses, and nothing else. */
  fun showLenses(isLenses: Boolean) {
    if (draft.isLenses != isLenses) act { it.showLenses(isLenses) }
  }

  /** Keeps what was signed on this device and puts it on the page. */
  fun sign(made: Signature) {
    kept.signature = made
    change { it.stopSigning() }
    put { region, canvas -> add(MarkupKind.Signature, region, canvas, signature = made) }
  }

  /** Other tools are shown. */
  fun leave() = act { it.choose(if (it.tool.kind == null) MarkupTool.Pen else it.tool) }
}
