package de.opennoodle.gallery.core.rest.editor

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.ApiCaller
import de.opennoodle.gallery.core.rest.transfer.errorOf as fileErrorOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import java.io.IOException
import java.time.LocalTime

sealed interface EditorState {
  data object Loading : EditorState

  /** It could not open: offline, gone, or refused. Nothing was changed. */
  data class Failed(val error: AppError) : EditorState

  /**
   * Open. [original] is what the server has, [history] what is shown and how it came to be. [error] is why the last save did not
   * finish; what was saved before it is in [original] already.
   */
  data class Ready(
    val tools: EditTools,
    val size: PhotoSize?,
    val original: EditDraft,
    val history: EditHistory,
    val saving: Boolean = false,
    val error: AppError? = null,
    /** The server's crop, mirror or turn are of a kind this app cannot keep: they are shown as they are and not offered. */
    val transformsLocked: Boolean = false,
    /** Which colours the server knows, and whether it straightens. */
    val support: AdjustSupport = AdjustSupport(),
    /** [error] is of a copy, not of saving. */
    val copyFailed: Boolean = false,
    /** The server knows drawings, and this app all that is drawn on this photo. */
    val canDraw: Boolean = false,
    /** Something is drawn that this app does not know: it stays as it is, and no copy can be made of it. */
    val hasUnknownMarks: Boolean = false,
    /** Lenses can be put on this photo. */
    val canWear: Boolean = false,
    /** When the photo was taken, on the clock where it was. */
    val takenHere: LocalTime? = null,
  ) : EditorState {
    val draft: EditDraft get() = history.present
    val adjustDiffers: Boolean get() = draft.adjust != original.adjust || draft.cleared && support.hasMore
    val marksDiffer: Boolean get() = canDraw && draft.seenMarks != original.marks
    val hasChanges: Boolean get() = adjustDiffers || marksDiffer || draft.differsFrom(original, size)
    /** The server found its faces on the photo with its edits, so they are only where this photo has them without any. */
    val facesFit: Boolean get() = original.transform.isNone && original.adjust.straighten == 0.0
    val canReset: Boolean get() = draft.copy(cleared = true) != draft.reset()

    /** The copy is made of what is sent, so every edit has to be known here. */
    val offersCopy: Boolean get() = tools.copies && !transformsLocked && !hasUnknownMarks

    /** Also of edits that are saved already. Of the untouched original there is nothing to make. */
    val canCopy: Boolean
      get() = offersCopy && (!draft.transform.isNone || !draft.adjust.isNeutral || draft.seenMarks.isNotEmpty()) &&
        // The server keeps what this app does not know, so it cannot be told that a reset took that away.
        !(draft.cleared && support.hasMore && !draft.adjust.isNeutral)
  }

  /** Everything was saved, and the server has made the new pictures or was given ten seconds to. */
  data object Saved : EditorState

  /** What was on the screen is a photo of its own, and the one that was opened is as it was. */
  data class Copied(val stacked: Boolean) : EditorState
}

/**
 * One opening of the editor for [photo]: reads what the server has, holds the changes with their history, and saves them in the
 * order the server can take them (`withImageAdjust`): a drawing first, then colours, then crop, mirror and turn, each once the server
 * has rendered the one before, so that two jobs never draw one photo at once; a trim on its own. [edited] tells of a photo whose new pictures are stored
 * (the sync's `AssetEditReadyV2`); the editor waits for it at most [patienceMs], as the Flutter app does, and then closes anyway.
 */
class EditSession(
  val photo: RemoteId,
  private val tools: EditTools,
  private val server: EditCalls,
  private val edited: Flow<RemoteId>,
  private val scope: CoroutineScope,
  /** What was shown before the process ended. */
  restored: Kept? = null,
  private val patienceMs: Long = 10_000,
  /** Takes the files of the uploaded stickers on the photo, and says which of them can be drawn now. */
  private val keepPictures: suspend (Map<String, ByteArray>) -> Set<String> = { it.keys },
) {
  /** What survives the process: the history, so that undo still works, and nothing the server has to say again. */
  @Serializable
  data class Kept(val photo: String, val history: EditHistory)

  private val _state = MutableStateFlow<EditorState>(EditorState.Loading)
  val state: StateFlow<EditorState> = _state

  private var kept: EditHistory? = restored?.history
  private var loading: Job? = null

  init {
    load()
  }

  /** Again after a failure. */
  fun load() {
    if (loading?.isActive == true || _state.value is EditorState.Ready) return
    _state.value = EditorState.Loading
    loading = scope.launch {
      _state.value = try {
        read()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        EditorState.Failed(errorOf(e))
      }
    }
  }

  private suspend fun read(): EditorState {
    val facts = server.photo(photo)
    val actions = if (tools.transforms) server.edits(photo) else emptyList()
    val transform = TransformEdits.of(actions, facts.size)
    val (adjust, support) = if (tools.adjust) server.adjust(photo) else AdjustRead()
    val trim = if (tools.trim) server.trim(photo) ?: Trim.whole(facts.durationMs ?: 0) else null
    val read = if (tools.adjust) server.markup(photo) else null
    val drawn = read?.let { all ->
      val pictures = if (all.pictures.isEmpty()) emptySet() else keepPictures(all.pictures)
      // A sticker without its picture cannot be drawn again, so nothing is.
      all.copy(hasUnknown = all.hasUnknown || all.marks.any { it.kind == MarkupKind.Picture && it.picture !in pictures })
    }
    val original = EditDraft(transform ?: TransformEdits(), adjust = adjust, trim = trim, marks = drawn?.marks.orEmpty())
    // A crop needs the photo's size, which an old photo may lack: then crop, mirror and turn are not offered.
    val locked = transform == null || facts.size == null
    val history = kept?.takeIf { !locked } ?: EditHistory(original)
    kept = null
    // Without the photo's size the pictures of a drawing cannot be made.
    val canDraw = drawn != null && !drawn.hasUnknown && facts.size != null
    return EditorState.Ready(
      tools, facts.size, original, history, transformsLocked = locked, support = support,
      canDraw = canDraw, hasUnknownMarks = drawn?.hasUnknown == true, canWear = canDraw && server.hasLenses(), takenHere = facts.takenHere,
    )
  }

  /** A step of its own. */
  fun change(to: EditDraft) = ready { it.copy(history = it.history.changed(to)) }

  /** Under a finger: shown, and one step once [settle]d. */
  fun move(to: EditDraft) = ready { it.copy(history = it.history.moving(to)) }

  /** What is drawn now; one step once nothing of it [isOpen]. */
  fun draw(marks: List<MarkupMark>, isOpen: Boolean) = ready { it.copy(history = it.history.drawn(marks, isOpen)) }

  fun settle() = ready { it.copy(history = it.history.settled()) }

  /** What a portrait may be of. None where the server cannot say: the nearest thing is the subject then. */
  suspend fun faces(): List<CropBox> = try {
    if ((state.value as? EditorState.Ready)?.facesFit == true) server.faces(photo) else emptyList()
  } catch (e: CancellationException) {
    throw e
  } catch (_: Exception) {
    emptyList()
  }

  /** The two eyes of every face, for a lens; null where the server cannot say now. */
  suspend fun eyes(): List<List<Double>>? = try {
    server.eyes(photo)
  } catch (e: CancellationException) {
    throw e
  } catch (_: Exception) {
    null
  }

  fun undo() = ready { it.copy(history = it.history.undo()) }

  fun redo() = ready { it.copy(history = it.history.redo()) }

  /** To any step of the History list. */
  fun jump(index: Int) = ready { it.copy(history = it.history.jump(index)) }

  /** Back to the photo as it was taken (`resetEdits`), as one step that undo takes back. */
  fun reset() = ready { it.copy(history = it.history.changed(it.draft.reset())) }

  private inline fun ready(change: (EditorState.Ready) -> EditorState.Ready) {
    _state.update { state -> if (state is EditorState.Ready && !state.saving) change(state) else state }
  }

  fun keep(): Kept? = (state.value as? EditorState.Ready)?.let { Kept("$photo", it.history.settled()) }

  /** Null when everything was saved. What was saved before a failure stays saved, and is not sent again. */
  suspend fun save(drawer: MarkupDrawer = NoDrawer): AppError? {
    val start = state.value as? EditorState.Ready ?: return null
    if (start.saving) return null
    val draft = start.draft
    var original = start.original
    _state.value = start.copy(history = start.history.settled(), saving = true, error = null, copyFailed = false)
    return try {
      (server as? PhoneEdits)?.let {
        it.copy(draft)
        _state.value = EditorState.Saved
        return null
      }
      if (start.canDraw && draft.drawsAnew(original)) {
        val upload = upload(draft, start.size, drawer)
        val ready = readiness()
        if (upload == null) server.removeMarkup(photo) else server.saveMarkup(photo, upload)
        original = original.copy(marks = draft.seenMarks)
        if (start.adjustDiffers || draft.transformDiffers(original, start.size)) ready.await() else ready.cancel()
      }
      if (start.adjustDiffers) {
        if (draft.cleared && start.support.hasMore && !draft.adjust.isNeutral) {
          val cleared = readiness()
          server.removeAdjust(photo)
          original = original.copy(adjust = Adjust.Neutral)
          cleared.await()
        }
        val ready = readiness()
        // Zeros are sent like any other value, so that what this app does not know stays; only a reset takes that away too.
        if (draft.adjust.isNeutral && (draft.cleared || !start.support.looks)) server.removeAdjust(photo) else server.saveAdjust(photo, draft.adjust, start.support)
        original = original.copy(adjust = draft.adjust)
        // The turn's job would otherwise draw the photo while the colours' job does.
        if (draft.transformDiffers(original, start.size)) ready.await() else ready.cancel()
      }
      if (draft.transformDiffers(original, start.size)) {
        val size = start.size ?: throw AppException(AppError.Unsupported)
        val ready = readiness()
        server.saveEdits(photo, draft.transform.actions(size))
        original = original.copy(transform = draft.transform, ratio = draft.ratio)
        ready.await()
      }
      if (draft.trimDiffers(original)) {
        val ready = readiness()
        server.saveTrim(photo, draft.trim!!)
        original = original.copy(trim = draft.trim)
        ready.await()
      }
      _state.value = EditorState.Saved
      null
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      val error = errorOf(e)
      _state.update { (it as? EditorState.Ready)?.copy(original = original, saving = false, error = error) ?: it }
      error
    }
  }

  /** What is on the screen as another photo. Null when it was made. A lost answer is asked for again without a second copy. */
  suspend fun saveCopy(drawer: MarkupDrawer = NoDrawer): AppError? {
    val start = state.value as? EditorState.Ready ?: return null
    val size = start.size ?: return null
    if (start.saving || !start.canCopy) return null
    val draft = start.draft
    _state.value = start.copy(history = start.history.settled(), saving = true, error = null, copyFailed = false)
    return try {
      // Zeros are sent only to keep what this app does not know.
      val colours = draft.adjust.takeUnless { it.isNeutral && (draft.cleared || !start.support.hasMore) }
      val markup = if (start.canDraw) upload(draft, size, drawer) else null
      _state.value = EditorState.Copied(server.saveCopy(photo, draft.transform.actions(size), colours, start.support, markup).stacked)
      null
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      val error = errorOf(e)
      _state.update { (it as? EditorState.Ready)?.copy(saving = false, error = error, copyFailed = true) ?: it }
      error
    }
  }

  /** The drawing with its pictures; null without one. */
  private suspend fun upload(draft: EditDraft, size: PhotoSize?, drawer: MarkupDrawer): MarkupUpload? {
    val marks = draft.seenMarks
    if (marks.isEmpty() || size == null) return null
    return drawer.draw(marks, draft.markupView(size.width.toDouble(), size.height.toDouble()), maxOf(size.width, size.height))
  }

  /** Listens before asking, so that a quick answer is not missed. */
  private fun readiness(): Deferred<RemoteId?> = scope.async(start = CoroutineStart.UNDISPATCHED) {
    withTimeoutOrNull(patienceMs) { edited.first { it == photo } }
  }

  private fun errorOf(e: Exception): AppError = when {
    // What fails on the phone is no matter of a server.
    server is PhoneEdits -> fileErrorOf(e)
    e is AppException -> e.error
    e is IOException -> AppError.Unreachable
    else -> AppError.Bug(e)
  }

  companion object {
    fun restore(text: String): Kept? = try {
      ApiCaller.json.decodeFromString(Kept.serializer(), text)
    } catch (_: Exception) {
      null
    }

    /** Android ends an app that keeps more than about a megabyte, so with a large drawing the oldest steps go first. */
    fun write(kept: Kept): String? {
      var all = kept
      while (true) {
        val text = ApiCaller.json.encodeToString(Kept.serializer(), all)
        if (text.length <= MOST_KEPT) return text
        val history = all.history
        if (history.past.isEmpty() && history.future.isEmpty()) return null
        all = all.copy(history = history.halved())
      }
    }

    private const val MOST_KEPT = 200_000

    private val NoDrawer = MarkupDrawer { _, _, _ -> error("nothing draws here") }
  }
}
