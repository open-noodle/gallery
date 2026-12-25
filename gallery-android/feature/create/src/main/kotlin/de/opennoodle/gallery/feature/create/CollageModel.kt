package de.opennoodle.gallery.feature.create

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.create.CollageMaker
import de.opennoodle.gallery.core.model.create.CreatePhoto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One collage on screen: the maker, its pictures, and saving it. */
class CollageModel(val ports: CreatePorts, maker: CollageMaker, private val now: () -> Instant = Instant::now) {
  sealed interface Saving {
    data object None : Saving
    data object Busy : Saving
    data object Failed : Saving
    data class Done(val outcome: CollageOutcome) : Saving
  }

  var maker by mutableStateOf(maker)
    private set
  var saving by mutableStateOf<Saving>(Saving.None)
    private set

  /** For the page. */
  val pictures = mutableStateMapOf<RemoteId, Bitmap>()

  /** For the strip. */
  val small = mutableStateMapOf<RemoteId, Bitmap>()

  /** A changed page is another collage, which can be saved again. Selecting a frame changes nothing of it. */
  fun change(change: (CollageMaker) -> CollageMaker) {
    val before = maker
    maker = change(before)
    if (!looksSame(before, maker) && saving != Saving.Busy) saving = Saving.None
  }

  private fun looksSame(a: CollageMaker, b: CollageMaker) = a.chosen == b.chosen && a.design == b.design && a.chosen.all { a.viewOf(it) == b.viewOf(it) }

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
    if (saving == Saving.Busy) return null
    saving = Saving.Busy
    val wanted = maker
    return ports.scope.launch {
      val ended = try {
        val jpeg = withContext(Dispatchers.Default) {
          CollageDrawing.jpeg(wanted) { photo, side ->
            // A large picture that cannot be had is no reason to lose the collage.
            ports.pictureOrNull(photo, CreatePictureSize.Saved(side)) ?: ports.picture(photo, CreatePictureSize.Page)
          }
        }
        Saving.Done(ports.save(jpeg, fileName(now(), ZoneId.systemDefault())))
      } catch (e: CancellationException) {
        saving = Saving.Failed
        throw e
      } catch (_: Exception) {
        Saving.Failed
      } catch (_: OutOfMemoryError) {
        Saving.Failed
      }
      // What was changed meanwhile is not saved yet.
      saving = if (ended is Saving.Done && !looksSame(maker, wanted)) Saving.None else ended
    }
  }

  companion object {
    private val time = DateTimeFormatter.ofPattern("uuuu-MM-dd-HHmmss", Locale.ROOT)

    /** In the calendar and digits photos have, whatever the phone's are. */
    internal fun fileName(at: Instant, zone: ZoneId, kind: String = "collage", ending: String = "jpg"): String =
      "$kind-${time.format(at.atZone(zone))}.$ending"

    /** What is on the page outlives the process; its pictures are loaded again. */
    fun saver(ports: CreatePorts): Saver<CollageModel, String> = Saver(
      save = { Json.encodeToString(CollageMaker.serializer(), it.maker) },
      restore = { CollageModel(ports, Json.decodeFromString(CollageMaker.serializer(), it)) },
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
