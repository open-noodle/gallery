package de.opennoodle.gallery.core.rest.editor

import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.emptyFlow
import java.time.LocalTime

/**
 * What an [EditSession] asks for a photo that is edited on this phone. No server is asked: the file says how large it is, it has no
 * edits, and [copy] saves everything at once, as another photo.
 */
class PhoneEdits(private val size: suspend () -> PhotoSize, internal val copy: suspend (EditDraft) -> Unit, private val takenHere: LocalTime? = null) : EditCalls {
  fun session(scope: CoroutineScope, kept: EditSession.Kept? = null) = EditSession(NONE, TOOLS, this, emptyFlow(), scope, kept)

  override suspend fun photo(id: RemoteId) = EditedPhoto(size(), false, null, takenHere)
  override suspend fun edits(id: RemoteId) = emptyList<EditAction>()
  override suspend fun adjust(id: RemoteId) = AdjustRead(support = AdjustSupport(looks = true, straighten = true))
  override suspend fun markup(id: RemoteId) = MarkupRead()
  override suspend fun faces(id: RemoteId) = emptyList<CropBox>()

  /** The app draws them itself. Nobody looks for faces, so they are put on by hand. */
  override suspend fun hasLenses() = true
  override suspend fun eyes(id: RemoteId) = emptyList<List<Double>>()
  override suspend fun trim(id: RemoteId): Trim? = null

  override suspend fun saveEdits(id: RemoteId, actions: List<EditAction>) = onlyCopied()
  override suspend fun saveAdjust(id: RemoteId, adjust: Adjust, support: AdjustSupport) = onlyCopied()
  override suspend fun removeAdjust(id: RemoteId) = onlyCopied()
  override suspend fun saveMarkup(id: RemoteId, markup: MarkupUpload) = onlyCopied()
  override suspend fun removeMarkup(id: RemoteId) = onlyCopied()
  override suspend fun saveCopy(id: RemoteId, actions: List<EditAction>, adjust: Adjust?, support: AdjustSupport, markup: MarkupUpload?): EditCopy = error(ONLY_COPIED)
  override suspend fun saveTrim(id: RemoteId, trim: Trim) = onlyCopied()

  private fun onlyCopied(): Unit = error(ONLY_COPIED)

  companion object {
    /** Portrait needs the server's depth map, and videos are not made on the phone. */
    val TOOLS = EditTools(transforms = true, adjust = true)

    private const val ONLY_COPIED = "a photo of this phone is copied, never sent"

    /** It has no id on a server, and nothing is asked by it. */
    private val NONE = RemoteId(0, 0)
  }
}
