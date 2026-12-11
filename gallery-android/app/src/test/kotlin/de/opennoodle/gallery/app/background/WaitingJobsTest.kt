package de.opennoodle.gallery.app.background

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What `BackupJobService` remembers of a job until the app has come up. */
class WaitingJobsTest {
  // At once, on this thread: as a pool thread that gets there before the one that started the job.
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + CoroutineExceptionHandler { _, _ -> })
  private val jobs = WaitingJobs()

  @After fun end() = scope.cancel()

  @Test
  fun `a job handed on before its start returned waits no more, so a stop goes to the backup`() {
    jobs.start(scope, 9_001) {}
    assertFalse(jobs.stop(9_001))
  }

  @Test
  fun `a job whose start failed waits no more either`() {
    jobs.start(scope, 9_002) { error("the app could not come up") }
    assertFalse(jobs.stop(9_002))
  }

  @Test
  fun `a job that still waits is called off by a stop`() {
    val up = CompletableDeferred<Unit>()
    var handed = false
    jobs.start(scope, 9_003) { up.await(); handed = true }
    assertTrue(jobs.stop(9_003))
    up.complete(Unit)
    assertFalse(handed)
  }
}
