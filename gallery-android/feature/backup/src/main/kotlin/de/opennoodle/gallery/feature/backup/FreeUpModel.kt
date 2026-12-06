package de.opennoodle.gallery.feature.backup

import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.DeviceDeletion
import de.opennoodle.gallery.core.api.FreeUpKeep
import de.opennoodle.gallery.core.api.FreeUpOutcome
import de.opennoodle.gallery.core.api.FreeUpRemoval
import de.opennoodle.gallery.core.api.FreeUpRules
import de.opennoodle.gallery.core.api.FreeUpScan
import de.opennoodle.gallery.core.api.FreeUpSettings
import de.opennoodle.gallery.core.api.FreeUpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

// Free up space (slice 33, `cleanup.provider.dart`, `free_up_space_settings.dart`): choose what stays, scan, look at what would go,
// and have Android take it to the phone's trash. Nothing goes that the server does not have as it is when it goes.

/** The steps of Free up space. */
sealed interface FreeUpStage {
  data object Choosing : FreeUpStage
  data object Scanning : FreeUpStage

  /** Null: what the server has is not known yet, so nothing is offered. */
  data class Found(val scan: FreeUpScan?) : FreeUpStage
  data class Removing(val handled: Int, val total: Int) : FreeUpStage
  data class Done(val outcome: FreeUpOutcome, val notOnServer: Int) : FreeUpStage
}

/** The choices, remembered through [save], and the step the page is at. One per page; what it removes is its own. */
class FreeUpModel(
  private val scope: CoroutineScope,
  private val source: FreeUpSource,
  private val deletion: DeviceDeletion,
  saved: () -> FreeUpSettings,
  private val save: (FreeUpSettings) -> Unit,
  private val now: () -> Long,
  private val batch: Int = FreeUpRemoval.BATCH,
) {
  private val chosen = MutableStateFlow(saved())
  val settings: StateFlow<FreeUpSettings> = chosen.asStateFlow()
  private val step = MutableStateFlow<FreeUpStage>(FreeUpStage.Choosing)
  val stage: StateFlow<FreeUpStage> = step.asStateFlow()

  /** Shown at all: deleting files of this phone is on (`DeviceDeletionSwitch`). */
  val isOffered: Boolean get() = deletion.isAllowed

  val isBusy: Boolean get() = step.value is FreeUpStage.Scanning || step.value is FreeUpStage.Removing

  /** Null until a cutoff was chosen. */
  val rules: FreeUpRules?
    get() = chosen.value.let { settings ->
      settings.cutoffDays?.let { FreeUpRules(now() - it * DAY, settings.keepFavorites, settings.keep, settings.keptAlbums) }
    }

  /** The preset the cutoff is, if it is one. */
  val preset: Int? get() = chosen.value.cutoffDays?.takeIf { it in PRESETS }

  fun keep(days: Int) = change { it.copy(cutoffDays = days) }

  /** A day of the calendar: the whole days between it and now. */
  fun pick(date: Long) = keep(((now() - date) / DAY).toInt().coerceAtLeast(0))

  fun keepFavorites(on: Boolean) = change { it.copy(keepFavorites = on) }

  fun keepType(type: FreeUpKeep) = change { it.copy(keep = type) }

  fun toggleAlbum(album: DeviceAlbumId) = change { it.copy(keptAlbums = if (album in it.keptAlbums) it.keptAlbums - album else it.keptAlbums + album) }

  /**
   * The phone's albums as they are now. The first time, those of messaging apps are kept (`applyDefaultAlbumSelections`); kept albums
   * that are gone are forgotten (`cleanupStaleAlbumIds`).
   */
  fun albumsKnown(albums: List<DeviceAlbum>) {
    if (albums.isEmpty()) return
    val ids = albums.mapTo(HashSet()) { it.id }
    val now = chosen.value
    val kept = (if (now.albumsChosen) now.keptAlbums else now.keptAlbums + FreeUpRemoval.messagingAlbums(albums)).filterTo(LinkedHashSet()) { it in ids }
    if (kept != now.keptAlbums || !now.albumsChosen) change { it.copy(keptAlbums = kept, albumsChosen = true) }
  }

  fun scan() {
    val rules = rules ?: return
    if (isBusy) return
    step.value = FreeUpStage.Scanning
    scope.launch {
      step.value = FreeUpStage.Found(
        try {
          source.scan(rules)
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          null
        },
      )
    }
  }

  /** What the scan found, after the user confirmed: each read again and the server asked again, then Android asks. */
  fun remove() {
    val scan = (step.value as? FreeUpStage.Found)?.scan ?: return
    if (scan.photos.isEmpty()) return
    val total = scan.photos.size
    step.value = FreeUpStage.Removing(0, total)
    scope.launch {
      val outcome = FreeUpRemoval.remove(scan.photos, deletion, batch) { handled -> step.value = FreeUpStage.Removing(handled, total) }
      step.value = FreeUpStage.Done(outcome, scan.notOnServer)
    }
  }

  /** Back to the choices. */
  fun again() {
    if (!isBusy) step.value = FreeUpStage.Choosing
  }

  private fun change(how: (FreeUpSettings) -> FreeUpSettings) {
    if (isBusy) return
    val next = how(chosen.value)
    if (next == chosen.value) return
    chosen.value = next
    save(next)
    step.value = FreeUpStage.Choosing
  }

  companion object {
    /** Flutter's presets, in days: 30, 60 and 90 days, 1, 2 and 3 years. */
    val PRESETS = listOf(30, 60, 90, 365, 730, 1095)
    private const val DAY = 86_400_000L
  }
}
