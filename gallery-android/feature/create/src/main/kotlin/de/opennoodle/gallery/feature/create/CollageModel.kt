package de.opennoodle.gallery.feature.create

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.create.Collage
import de.opennoodle.gallery.core.model.create.CollageDesign
import de.opennoodle.gallery.core.model.create.CollageMaker
import de.opennoodle.gallery.core.model.create.CollageView
import de.opennoodle.gallery.core.model.create.CreatePhoto
import de.opennoodle.gallery.core.rest.editor.EditDraft
import de.opennoodle.gallery.core.rest.editor.EditHistory
import de.opennoodle.gallery.core.rest.editor.MarkupBox
import de.opennoodle.gallery.core.rest.editor.MarkupMark
import de.opennoodle.gallery.core.rest.editor.MarkupView
import de.opennoodle.gallery.ui.editing.MarkupDesk
import de.opennoodle.gallery.ui.editing.MarkupPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One collage on screen: the maker, the looks of its photos, what is drawn on it, its pictures, and saving it. */
class CollageModel(val ports: CreatePorts, maker: CollageMaker, private val now: () -> Instant = Instant::now) {
  /** What is changed. */
  enum class Tab { Design, Looks, Markup }

  sealed interface Saving {
    data object None : Saving
    data object Busy : Saving
    data object Failed : Saving
    data class Done(val outcome: CollageOutcome) : Saving
  }

  var maker by mutableStateOf(maker)
    private set
  var looks by mutableStateOf(CollageLooks())
    private set
  var tab by mutableStateOf(Tab.Design)
    private set

  /** Of what is drawn. The marks are the page's: they stay where they are when a photo moves. */
  private var history by mutableStateOf(EditHistory(EditDraft()))
  val canUndo: Boolean get() = history.canUndo
  val canRedo: Boolean get() = history.canRedo
  val drawing = MarkupDesk(
    object : MarkupPage {
      override val marks get() = history.present.marks

      override fun draw(marks: List<MarkupMark>, isOpen: Boolean) {
        history = history.drawn(marks, isOpen)
      }

      override val place: Pair<MarkupView, MarkupBox>
        get() {
          val page = this@CollageModel.maker.design.page
          return MarkupView(Collage.PAGE_WIDTH, page.height) to MarkupBox(0.0, 0.0, Collage.PAGE_WIDTH, page.height)
        }
      override val hasMagnifier get() = false
    },
    ports.markup,
  )

  private var lastSaving by mutableStateOf<Saving>(Saving.None)

  /** The page [lastSaving] is about. */
  private var asked by mutableStateOf<Page?>(null)

  /** For the page. */
  val pictures = mutableStateMapOf<RemoteId, Bitmap>()

  /** For the strip. */
  val small = mutableStateMapOf<RemoteId, Bitmap>()

  /** Everything that can be seen on the page. */
  private data class Page(
    val chosen: List<RemoteId>, val design: CollageDesign, val views: List<CollageView>, val looks: List<CollageLook>, val marks: List<MarkupMark>,
  )

  private val page get() = Page(maker.chosen, maker.design, maker.chosen.map(maker::viewOf), maker.chosen.map(looks::of), history.present.seenMarks)

  /** A changed page is another collage, which can be saved again. Selecting a frame changes nothing of it. */
  val saving: Saving get() = if (lastSaving == Saving.Busy || asked == page) lastSaving else Saving.None

  fun change(change: (CollageMaker) -> CollageMaker) {
    maker = change(maker)
  }

  /** The look of the selected photo, or of all of them when none is selected. */
  var look: CollageLook
    get() = looks.of(selectedPhoto)
    set(value) {
      looks = looks.with(value, selectedPhoto)
    }

  private val selectedPhoto: RemoteId? get() = maker.selected?.let(maker.chosen::get)

  /** Whose picture the looks are shown on: the selected photo, or else the first one that is here. */
  val sample: Bitmap? get() = (selectedPhoto?.let(::listOf) ?: maker.chosen).firstNotNullOfOrNull(pictures::get)

  /** Drawing goes over the photos, so none stays selected under it. */
  fun open(tab: Tab) {
    if (tab == Tab.Markup) maker = maker.deselect() else drawing.leave()
    this.tab = tab
  }

  fun undo() {
    drawing.finish()
    history = history.undo()
  }

  fun redo() {
    drawing.finish()
    history = history.redo()
  }

  /** The pictures of the photos on the page that are not here yet. One that cannot be had is a gray place until it is asked for again. */
  suspend fun load() = coroutineScope {
    for (photo in maker.photos) {
      if (photo.id in maker.chosen && photo.id !in pictures) launch { pictureOrNull(photo, CreatePictureSize.Page)?.let { pictures[photo.id] = it } }
    }
  }

  suspend fun loadSmall(photo: CreatePhoto) {
    if (photo.id !in small) pictureOrNull(photo, CreatePictureSize.Small)?.let { small[photo.id] = it }
  }

  private suspend fun pictureOrNull(photo: CreatePhoto, size: CreatePictureSize) = ports.pictureOrNull(photo, size)

  /** In the app's scope: it goes on when the page is left. */
  fun save(): Job? {
    if (lastSaving == Saving.Busy) return null
    drawing.finish()
    lastSaving = Saving.Busy
    // What is changed meanwhile is not saved yet.
    val wanted = page
    asked = wanted
    val maker = maker
    val looks = looks
    return ports.scope.launch {
      val ended = try {
        val jpeg = withContext(Dispatchers.Default) {
          CollageDrawing.jpeg(maker, looks, wanted.marks) { photo, side ->
            // A large picture that cannot be had is no reason to lose the collage.
            ports.pictureOrNull(photo, CreatePictureSize.Saved(side)) ?: ports.picture(photo, CreatePictureSize.Page)
          }
        }
        Saving.Done(ports.save(jpeg, fileName(now(), ZoneId.systemDefault())))
      } catch (e: CancellationException) {
        failed()
        throw e
      } catch (_: Exception) {
        Saving.Failed
      } catch (_: OutOfMemoryError) {
        Saving.Failed
      }
      if (ended == Saving.Failed) failed() else lastSaving = ended
    }
  }

  /** That is said, also when the page was changed meanwhile. */
  private fun failed() {
    asked = page
    lastSaving = Saving.Failed
  }

  companion object {
    private val time = DateTimeFormatter.ofPattern("uuuu-MM-dd-HHmmss", Locale.ROOT)

    /** In the calendar and digits photos have, whatever the phone's are. */
    internal fun fileName(at: Instant, zone: ZoneId): String = "collage-${time.format(at.atZone(zone))}.jpg"

    /** What is on the page outlives the process; its pictures are loaded again, and there is no way back to earlier drawings. */
    fun saver(ports: CreatePorts): Saver<CollageModel, String> = Saver(
      save = { Json.encodeToString(Kept.serializer(), Kept(it.maker, it.looks, fitting(it.history.present.marks), it.tab)) },
      restore = { text ->
        // An earlier version of the app kept the maker alone.
        val isMaker = "maker" !in Json.parseToJsonElement(text).jsonObject
        val kept = Json.decodeFromString(Kept.serializer(), if (isMaker) """{"maker":$text}""" else text)
        CollageModel(ports, kept.maker).apply {
          looks = kept.looks
          history = EditHistory(EditDraft(marks = kept.marks))
          tab = kept.tab
        }
      },
    )

    /** Android ends an app that keeps more than about a megabyte, so of a very large drawing only what came first is kept. */
    private fun fitting(marks: List<MarkupMark>): List<MarkupMark> {
      var length = 0
      return marks.takeWhile {
        length += Json.encodeToString(MarkupMark.serializer(), it).length
        length <= MOST_DRAWN
      }
    }

    private const val MOST_DRAWN = 200_000

    @Serializable
    private data class Kept(
      val maker: CollageMaker, val looks: CollageLooks = CollageLooks(), val marks: List<MarkupMark> = emptyList(), val tab: Tab = Tab.Design,
    )
  }
}

/** Null when it cannot be had now. */
internal suspend fun CreatePorts.pictureOrNull(photo: CreatePhoto, size: CreatePictureSize): Bitmap? = try {
  picture(photo, size)
} catch (e: CancellationException) {
  throw e
} catch (_: Exception) {
  null
} catch (_: OutOfMemoryError) {
  null
}
