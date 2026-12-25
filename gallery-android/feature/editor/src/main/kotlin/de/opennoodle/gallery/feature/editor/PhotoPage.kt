package de.opennoodle.gallery.feature.editor

import de.opennoodle.gallery.core.rest.editor.EditSession
import de.opennoodle.gallery.core.rest.editor.EditorState
import de.opennoodle.gallery.core.rest.editor.MarkupBox
import de.opennoodle.gallery.core.rest.editor.MarkupDrawer
import de.opennoodle.gallery.core.rest.editor.MarkupMark
import de.opennoodle.gallery.core.rest.editor.MarkupView
import de.opennoodle.gallery.ui.editing.MarkupDrawing
import de.opennoodle.gallery.ui.editing.MarkupPage
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** The photo as something to draw on: a drawing is a part of the editor's history, and lies in the middle of what the crop keeps. */
internal class PhotoPage(private val session: EditSession) : MarkupPage {
  private val ready get() = session.state.value as? EditorState.Ready
  override val marks: List<MarkupMark> get() = ready?.draft?.marks.orEmpty()

  override fun draw(marks: List<MarkupMark>, isOpen: Boolean) = session.draw(marks, isOpen)

  override val place: Pair<MarkupView, MarkupBox>?
    get() {
      val now = ready ?: return null
      val size = now.size ?: return null
      val view = now.draft.markupView(size.width.toDouble(), size.height.toDouble())
      return view to now.draft.keptOf(view)
    }

  override val hasMagnifier get() = true
}

internal fun markupDrawer(on: CoroutineDispatcher) = MarkupDrawer { marks, view, longest -> withContext(on) { MarkupDrawing.upload(marks, view, longest) } }
