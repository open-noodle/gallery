package de.opennoodle.gallery.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

/** One rule for "the server cannot be reached from here", which every screen says the same way. */
class AppErrorTest {
  @Test
  fun `the server is away without a network, without an answer, and where the network may not or not yet be used`() {
    val away = listOf(AppError.Offline, AppError.Unreachable, AppError.LocalNetworkNotAllowed, AppError.UnverifiedNetwork)
    val there = listOf(
      AppError.Unauthorized, AppError.Forbidden, AppError.Gone, AppError.Unsupported, AppError.Quota, AppError.DeviceFull,
      AppError.Validation(null), AppError.Bug(null),
    )
    assertEquals(away.map { true }, away.map { it.isServerAway })
    assertEquals(there.map { false }, there.map { it.isServerAway })
  }
}
