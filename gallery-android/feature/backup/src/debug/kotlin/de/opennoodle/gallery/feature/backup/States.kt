package de.opennoodle.gallery.feature.backup

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.DeviceAccess
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.HashCounts
import de.opennoodle.gallery.core.api.HashPhase
import de.opennoodle.gallery.core.api.HashStatus
import de.opennoodle.gallery.core.api.IndexPhase
import de.opennoodle.gallery.core.api.IndexStatus
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.api.UnverifiedNetwork
import de.opennoodle.gallery.core.backup.AttemptError
import de.opennoodle.gallery.core.backup.BackgroundRun
import de.opennoodle.gallery.core.backup.BackupStatus
import de.opennoodle.gallery.core.backup.BackupTotals
import de.opennoodle.gallery.core.backup.GlobalReason
import de.opennoodle.gallery.core.backup.RunEnd
import de.opennoodle.gallery.core.backup.RunEnded
import de.opennoodle.gallery.core.backup.RunKind
import de.opennoodle.gallery.core.backup.Source
import de.opennoodle.gallery.core.backup.StandbyBucket
import de.opennoodle.gallery.core.backup.UploadKind
import de.opennoodle.gallery.core.backup.UploadingFile
import de.opennoodle.gallery.core.model.DeviceKey

// Made-up situations for the gallery of states and for tests. None of this is in a release.

/** Monday, 1 December 2025, 16:00 in UTC. */
internal const val NOW = 1_764_604_800_000L

/** Saturday, 15 November 2025, 12:00 in UTC: November everywhere. */
internal const val NOVEMBER = 1_763_208_000_000L

internal fun album(
  name: String, count: Int, selection: AlbumSelection = AlbumSelection.None, bytes: Long = count * 4_000_000L, camera: Boolean = name == "Camera", mounted: Boolean = true,
) = DeviceAlbum(
  DeviceAlbumId("external_primary", name), name, camera, count, if (count == 0) null else DeviceKey("external_primary", "v1", name.hashCode().toLong()), NOW, selection,
  mounted, bytes,
)

internal val SomeAlbums = listOf(
  album("Camera", 12_480, AlbumSelection.Selected, 84_200_000_000), album("Screenshots", 341, bytes = 400_000_000), album("WhatsApp Images", 2_318, bytes = 1_100_000_000),
  album("WhatsApp Video", 96, bytes = 3_800_000_000), album("Downloads", 127, AlbumSelection.Excluded, 900_000_000), album("Instagram", 1, bytes = 2_400_000),
)

/** [ready] wait with nothing of their own in the way, [failing] and [hashing] wait too. */
internal fun totals(
  backedUp: Int = 12_480, ready: Int = 0, trashed: Int = 0, confirming: Int = 0, kept: Int = 0, attention: Int = 0, unreadable: Int = 0, unsupported: Int = 0,
  hashing: Int = 0, failing: Int = 0, leftOut: Int = 0, keptOff: Int = 0,
): BackupTotals {
  val waiting = ready + hashing + failing
  return BackupTotals(
    backedUp + trashed + confirming + kept + attention + waiting + unreadable, backedUp, trashed, confirming, kept, attention, waiting, unreadable, unsupported, hashing,
    if (failing == 0) emptyMap() else mapOf(AttemptError.TooLarge to failing), leftOut, keptOff,
  )
}

internal fun uploading(n: Int) = List(n) { i ->
  UploadingFile(Source.Device(DeviceKey("external_primary", "v1", 100L + i)), "IMG_$i.jpg", 1_000_000L * (i + 1), 4_000_000, UploadKind.Automatic, createdAt = NOVEMBER - i * DAY)
}

internal fun situation(
  totals: BackupTotals? = totals(),
  reason: GlobalReason? = null,
  photos: GlobalReason? = reason,
  videos: GlobalReason? = reason,
  onlyPicked: Boolean = false,
  uploading: Int = 0,
  indexed: Boolean = true,
  hashingStuck: Boolean = false,
  running: Boolean = uploading > 0,
  leftForNow: Boolean = false,
  checkedAt: Long? = NOW - 4 * 60_000,
  goodAt: Long? = null,
  armedAt: Long? = null,
  enabled: Boolean = reason != GlobalReason.Off,
  held: Set<String> = emptySet(),
  albums: List<DeviceAlbum>? = SomeAlbums,
  background: Background = Background(carriesOn = true, goodAt = goodAt, armedAt = armedAt),
  link: ServerLink? = ServerLink("https://photos.example.org", ServerState.Reachable),
  missing: Set<String> = emptySet(),
  phase: IndexPhase = if (indexed) IndexPhase.UpToDate else IndexPhase.Scanning("external_primary", 100),
  newestLeft: Long? = null,
  newestLeftWaits: Boolean = false,
) = Situation(
  BackupStatus(reason, photos, videos, totals, onlyPicked, uploading(uploading), checkedAt, held, enabled, running, leftForNow, NOW - 28 * DAY, newestLeft, newestLeftWaits), albums,
  IndexStatus(DeviceAccess(if (onlyPicked) MediaAccess.Partial else MediaAccess.Full, true), phase, if (indexed) NOW else null, 0, missing),
  HashStatus(if (hashingStuck) HashPhase.UpToDate else HashPhase.Running, HashCounts.None.copy(waiting = if (hashingStuck) 0 else totals?.hashing ?: 0)),
  link, SyncStatus(completedAt = checkedAt), background, NOW,
)

internal val SomeRuns = listOf(
  BackgroundRun(3, RunKind.Periodic, NOW - 7 * 3_600_000, "", NOW - 7 * 3_600_000 + 90_000, RunEnd(RunEnded.Done), 18, 0),
  BackgroundRun(2, RunKind.Upload, NOW - DAY, "", NOW - DAY + 360_000, RunEnd(RunEnded.Blocked, "NoUnmeteredNetwork"), 0, 0),
  BackgroundRun(1, RunKind.Charging, NOW - 2 * DAY, "", NOW - 2 * DAY + 60_000, RunEnd(RunEnded.Stopped, "10"), 3, 0),
)

/** One of each, by the name it has in the gallery. */
internal val States: Map<String, Pair<Situation, SystemFacts>> = buildMap {
  val waiting = totals(12_348, ready = 132)
  fun state(name: String, situation: Situation, system: SystemFacts = SystemFacts()) = put(name, situation to system)
  fun blocked(name: String, reason: GlobalReason, totals: BackupTotals? = waiting, link: ServerLink? = ServerLink("https://photos.example.org", ServerState.Reachable)) =
    state(name, situation(totals, reason, link = link))
  val away = ServerLink("https://photos.example.org", ServerState.Unreachable)
  state("loading", Situation.Unknown)
  state("not-set-up", situation(null, GlobalReason.Off, albums = listOf(album("Camera", 12_480), album("Screenshots", 341))))
  blocked("off", GlobalReason.Off)
  blocked("off-done", GlobalReason.Off, totals())
  blocked("off-unknown", GlobalReason.Off, null)
  blocked("no-photo-access", GlobalReason.NoPhotoAccess)
  blocked("needs-location", GlobalReason.NeedsLocation)
  state("nothing-chosen", situation(totals(0), albums = listOf(album("Camera", 12_480))))
  blocked("device-full", GlobalReason.DeviceFull)
  blocked("local-network", GlobalReason.LocalNetworkNotAllowed)
  blocked("new-network", GlobalReason.NetworkNotApproved, link = ServerLink("http://192.168.1.4:2283", ServerState.Unknown, unverifiedNetwork = UnverifiedNetwork("1")))
  state("offline", situation(null, GlobalReason.Offline, link = away.copy(offline = true)))
  blocked("offline-waiting", GlobalReason.Offline, link = away.copy(offline = true))
  state("offline-done", situation(totals(), GlobalReason.Offline, link = away.copy(offline = true), checkedAt = NOW - 5 * 3_600_000))
  state("server-away", situation(waiting, GlobalReason.ServerUnreachable, link = away, checkedAt = NOW - 6 * DAY, newestLeft = NOVEMBER))
  blocked("wrong-server", GlobalReason.NotThisServer, link = ServerLink("https://photos.example.org", notThisServer = true))
  blocked("cannot-read", GlobalReason.CannotReadServer, null)
  blocked("checking", GlobalReason.Checking, null)
  state("looking", situation(waiting, indexed = false))
  state("index-failed", situation(waiting, phase = IndexPhase.Failed(mapOf("external_primary" to "no cursor"))))
  blocked("server-trouble", GlobalReason.ServerTrouble)
  blocked("quota", GlobalReason.QuotaFull)
  blocked("unmetered", GlobalReason.NoUnmeteredNetwork)
  state("videos-unmetered", situation(totals(12_468, ready = 12), videos = GlobalReason.NoUnmeteredNetwork, leftForNow = true, newestLeft = NOVEMBER, newestLeftWaits = true))
  blocked("battery", GlobalReason.BatteryLow)
  blocked("charger", GlobalReason.NotCharging)
  state("paused", situation(waiting, GlobalReason.Paused, background = Background(pausedUntil = NOW + 3_600_000)))
  state("stale", situation(waiting, GlobalReason.NoUnmeteredNetwork, goodAt = NOW - 9 * DAY), SystemFacts(bucket = StandbyBucket.Rare))
  state("uploading", situation(waiting.copy(keptAsDuplicate = 12, notSupported = 4, inServerTrash = 2, total = waiting.total + 14), uploading = 3, newestLeft = NOVEMBER))
  state("preparing", situation(totals(12_000, hashing = 480)))
  state("queued", situation(waiting))
  state("unread", situation(totals(12_477, hashing = 3), hashingStuck = true))
  state("confirming", situation(totals(12_460, confirming = 20)))
  state("failed", situation(totals(12_476, failing = 2, unreadable = 2)))
  state("one-failed", situation(totals(1, failing = 1)))
  state("attention", situation(totals(12_479, attention = 1)))
  state("trashed", situation(totals(12_478, trashed = 2)))
  state("empty", situation(totals(0), albums = listOf(album("Camera", 0, AlbumSelection.Selected))))
  state("only-picked", situation(totals(214), onlyPicked = true, albums = listOf(album("Camera", 214, AlbumSelection.Selected))))
  state("some", situation(totals(12_460, kept = 12, leftOut = 2, unsupported = 4, keptOff = 3)))
  state("kept", situation(totals(0, kept = 3)))
  state("done", situation(totals()))
  state("done-one", situation(totals(1)))
  state("held-part", situation(totals(), held = setOf("AssetEditV9")))
  state("card-out", situation(totals(), missing = setOf("1234-5678"), albums = SomeAlbums + album("SD", 20, AlbumSelection.Selected, mounted = false)))
  state(
    "interrupted", situation(waiting, uploading = 3, background = Background(true, interruptedAt = NOW - 2 * DAY, forceStopped = true, runs = SomeRuns)),
  )
  state("background-limits", situation(totals(), background = Background(true, NOW, runs = SomeRuns)), SystemFacts(backgroundRestricted = true, hibernates = true, notifications = false))
  state("signed-out", situation(null, GlobalReason.SignedOut))
  state("session-ended", situation(null, GlobalReason.SignedOutByServer))
}
