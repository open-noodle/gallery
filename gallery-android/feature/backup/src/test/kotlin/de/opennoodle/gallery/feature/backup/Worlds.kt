package de.opennoodle.gallery.feature.backup

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.backup.GlobalReason

/** Every combination of what decides the sentence, as far as one can tell them apart. */
internal fun everySituation(): Sequence<Situation> = sequence {
  val reasons = GlobalReason.entries.map { Triple<GlobalReason?, GlobalReason?, GlobalReason?>(it, it, it) } + listOf(
    Triple(null, null, null), Triple(null, null, GlobalReason.NoUnmeteredNetwork), Triple(null, GlobalReason.NoUnmeteredNetwork, null),
  )
  val few = listOf(0, 3)
  for ((reason, photos, videos) in reasons) for (onlyPicked in listOf(false, true)) for (known in listOf(false, true)) for (stuck in listOf(false, true))
    for (running in 0..2) for (age in listOf(0L, 30 * 3_600_000L)) for (good in listOf<Long?>(null, NOW - 9 * DAY))
      for (bits in 0 until (1 shl 9)) {
        fun has(bit: Int) = few[bits shr bit and 1]
        // Those of `waiting`: failing, hashing and ready.
        val totals = totals(
          backedUp = has(0) * 100, trashed = has(1), confirming = has(2), kept = has(3), attention = has(4), unreadable = has(5), failing = has(6), hashing = has(7),
          ready = has(8), leftOut = if (bits == 0) 2 else 0, shared = if (bits == 1 && stuck) 2 else 0,
        )
        if (age != 0L && reason !in setOf(GlobalReason.Offline, GlobalReason.ServerUnreachable)) continue
        if (reason != null && running != 0) continue
        yield(
          situation(
            totals, reason, photos, videos, onlyPicked = onlyPicked, indexed = known, hashingStuck = stuck, running = running == 1, leftForNow = running == 2,
            checkedAt = NOW - age, goodAt = good, albums = listOf(album("Camera", 300, AlbumSelection.Selected)),
          ),
        )
      }
}
