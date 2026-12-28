package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.LibraryView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.SplittableRandom

/**
 * `spaceMergedAsset` of mobile/lib/data/db/main/query/shared_space_timeline.drift, word for word but for table and column
 * names, over many small random worlds. [MainTimeline] asks the same question in another shape; here it has to get the same
 * answer. The three deliberate differences (the camera folder always shown, one row per set of bytes, and none beside a server photo
 * with its bytes, whoever's it is, #1455) are added to the local half.
 */
class OracleTest {
  private val remote = """
    SELECT rae.id FROM remote_asset rae LEFT JOIN stack se ON rae.stack_id = se.id
    WHERE rae.deleted_at IS NULL AND rae.visibility = 'timeline'
    AND (
      (
        (?2 IS NULL AND rae.owner_id IN USERS AND rae.owner_id != ?1)
        OR (
          rae.owner_id = ?1
          AND NOT EXISTS (
            SELECT 1 FROM shared_space_asset ssa INNER JOIN shared_space_member ssm ON ssm.space_id = ssa.space_id
            WHERE ssa.asset_id = rae.id AND ssm.user_id = ?1 AND ssm.show_in_timeline = 0
          )
          AND NOT EXISTS (
            SELECT 1 FROM shared_space_library ssl INNER JOIN shared_space_member ssm ON ssm.space_id = ssl.space_id
            WHERE ssl.library_id = rae.library_id AND ssm.user_id = ?1 AND ssm.show_in_timeline = 0
          )
          AND NOT EXISTS (
            SELECT 1 FROM shared_space_album_asset ssaa
            INNER JOIN shared_space_album_link ssal ON ssal.album_id = ssaa.album_id
            INNER JOIN shared_space_member ssm ON ssm.space_id = ssal.space_id
            WHERE ssaa.asset_id = rae.id AND ssm.user_id = ?1 AND (
              ssm.show_in_timeline = 0 OR EXISTS (
                SELECT 1 FROM shared_space_album_hidden ssah
                WHERE ssah.space_id = ssal.space_id AND ssah.album_id = ssal.album_id AND ssah.user_id = ?1
              )
            )
          )
          AND ?2 IS NOT 'spaces'
          AND (
            ?2 IS NULL OR (
              NOT EXISTS (SELECT 1 FROM shared_space_asset ssa WHERE ssa.asset_id = rae.id)
              AND NOT EXISTS (SELECT 1 FROM shared_space_library ssl WHERE ssl.library_id = rae.library_id)
              AND NOT EXISTS (SELECT 1 FROM shared_space_album_asset ssaa WHERE ssaa.asset_id = rae.id)
            )
          )
        )
      )
      OR EXISTS (
        SELECT 1 FROM shared_space_asset ssa INNER JOIN shared_space_member ssm ON ssm.space_id = ssa.space_id
        WHERE ssa.asset_id = rae.id AND ssm.user_id = ?1 AND ssm.show_in_timeline = 1 AND ?2 IS NOT 'personal'
      )
      OR EXISTS (
        SELECT 1 FROM shared_space_library ssl INNER JOIN shared_space_member ssm ON ssm.space_id = ssl.space_id
        WHERE ssl.library_id = rae.library_id AND ssm.user_id = ?1 AND ssm.show_in_timeline = 1 AND ?2 IS NOT 'personal'
      )
      OR EXISTS (
        SELECT 1 FROM shared_space_album_asset ssaa
        INNER JOIN shared_space_album_link ssal ON ssal.album_id = ssaa.album_id
        INNER JOIN shared_space_member ssm ON ssm.space_id = ssal.space_id
        WHERE ssaa.asset_id = rae.id AND NOT EXISTS (
          SELECT 1 FROM shared_space_album_hidden ssah
          WHERE ssah.space_id = ssal.space_id AND ssah.album_id = ssal.album_id AND ssah.user_id = ?1
        ) AND ssm.user_id = ?1 AND ssm.show_in_timeline = 1 AND ?2 IS NOT 'personal'
      )
    )
    AND (
      rae.stack_id IS NULL OR rae.id = se.primary_asset_id
      OR NOT EXISTS (SELECT 1 FROM remote_asset cover WHERE cover.id = se.primary_asset_id)
    )
  """.replace("USERS", USERS)

  private val local = """
    SELECT lae.row_key FROM device_asset lae
    WHERE NOT EXISTS (
      SELECT 1 FROM remote_asset rae WHERE rae.checksum = lae.checksum AND rae.owner_id IN $USERS
    )
    AND ?2 IS NOT 'spaces'
    AND lae.album_key IN SHOWN
    AND (lae.checksum IS NULL OR lae.row_key = (
      SELECT min(e.row_key) FROM device_asset e WHERE e.checksum = lae.checksum AND e.album_key IN SHOWN
    ))
  """.replace(
    "SHOWN",
    "(SELECT a.album_key FROM device_album a LEFT JOIN device_album_choice c USING (volume, bucket_id) " +
      "WHERE coalesce(c.selection, CASE WHEN a.is_camera THEN 'selected' END) = 'selected' OR (a.is_camera AND c.selection = 'none'))",
  )

  private suspend fun World.random(seed: Long) {
    val random = SplittableRandom(seed)
    fun chance(percent: Int) = random.nextInt(100) < percent
    fun <T> List<T>.any() = this[random.nextInt(size)]
    val owners = listOf(viewer, viewer, "partner", "shy", "peer")
    val spaces = List(4) { "space $it" }
    val albums = List(4) { "album $it" }
    val libraries = List(2) { "library $it" }
    val stacks = List(3) { "stack $it" }
    val assets = List(40) { "asset $it" }
    val bytes = List(30) { "bytes $it" }
    partner("partner")
    partner("shy", inTimeline = false)
    for (space in spaces) {
      if (chance(80)) member(space, shown = chance(50))
      if (chance(50)) member(space, user = "peer", shown = chance(50))
      if (chance(40)) linkLibrary(space, libraries.any())
      for (album in albums) if (chance(40)) {
        linkAlbum(space, album, shown = chance(50))
        if (chance(40)) hide(space, album)
        if (chance(20)) hide(space, album, user = "peer")
      }
    }
    for (asset in assets) {
      asset(
        asset, owner = owners.any(), at = "2024-01-0${1 + random.nextInt(4)}T12:00:0${random.nextInt(3)}Z", checksum = bytes.any(),
        visibility = if (chance(85)) "timeline" else listOf("archive", "hidden", "locked").any(), deleted = chance(10),
        stack = if (chance(25)) stacks.any() else null, library = if (chance(25)) libraries.any() else null,
      )
      if (chance(30)) inSpace(spaces.any(), asset)
      if (chance(30)) inAlbum(albums.any(), asset)
    }
    for (stack in stacks) if (chance(70)) stack(stack, cover = if (chance(80)) assets.any() else "never synced")
    for ((i, choice) in (AlbumSelection.entries + null).withIndex()) album("bucket $i", choice, camera = chance(50))
    for (i in 0 until 20) {
      file("file $i", "bucket ${random.nextInt(4)}", at = "2024-01-0${1 + random.nextInt(4)}T12:00:0${random.nextInt(3)}Z", checksum = if (chance(80)) bytes.any() else null)
    }
  }

  @Test
  fun `the timeline holds what Flutter's query returns, in order, each once`() {
    val sizes = mutableListOf<Int>()
    for (seed in 1L..120L) world {
      random(seed)
      for (view in LibraryView.entries) {
        val name = when (view) {
          LibraryView.Both -> null
          LibraryView.Personal -> "personal"
          LibraryView.Spaces -> "spaces"
        }
        val expected = db.read {
          val shown = query(remote, id(viewer), name) { it.id(0) }
          val copies = shown.flatMap { asset ->
            query("SELECT d.row_key FROM remote_asset r JOIN device_asset d ON d.checksum = r.checksum WHERE r.id = ?1", asset) { it.long(0) }
          }.toSet()
          shown.map { nameOf(it) } + query(local, id(viewer), name) { it.long(0) }.filter { it !in copies }.map { fileName(it) }
        }
        assertEquals("seed $seed, $view", expected.sorted(), timeline(view).sorted())
        val snapshot = snapshot(view)
        val order = List(snapshot.size) { i ->
          db.read {
            val table = if (snapshot.flags[i] and 32 != 0) "remote_asset" else "device_asset"
            single("SELECT group_day, created_at FROM $table WHERE row_key = ?1", snapshot.keyLow(i)) { it.long(0) to it.long(1) }!!
          } to snapshot.keyLow(i)
        }
        assertEquals(order.sortedWith(compareByDescending<Pair<Pair<Long, Long>, Long>> { it.first.first }.thenByDescending { it.first.second }.thenByDescending { it.second }), order)
        assertEquals(snapshot.size, order.map { it.second }.toSet().size)
        sizes += snapshot.size
      }
    }
    // Worlds that show nothing would agree about anything.
    assertTrue("${sizes.average()}", sizes.average() > 10)
  }

  private companion object {
    const val USERS = "(SELECT ?1 UNION ALL SELECT shared_by_id FROM partner WHERE shared_with_id = ?1 AND in_timeline = 1)"
  }
}
