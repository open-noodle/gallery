package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AppError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskProgressTest {
  private val tasks = TaskProgressStore()
  private val only get() = tasks.tasks.value.values.single()

  @Test
  fun `a task counts its parts, and failed when one did`() {
    val run = TaskRun.begin(tasks, TaskKind.Bulk, 4, "", ActionVerb.Archive)
    assertEquals(TaskState.Running(0, 4), only.state)
    assertEquals(ActionVerb.Archive, only.verb)
    run.done()
    run.failed(AppError.Gone)
    run.failed(AppError.Offline, 2)
    assertEquals(TaskState.Running(4, 4), only.state)
    run.end()
    assertEquals("the first reason", TaskState.Failed(AppError.Gone), only.state)
    run.done(9)
    run.end(cancelled = true)
    run.progress(1, 2)
    assertEquals("what has ended stays as it was", TaskState.Failed(AppError.Gone), only.state)
  }

  @Test
  fun `one file shows its bytes, and several how far all of them are`() {
    TaskRun.begin(tasks, TaskKind.Download, 1, "a.jpg").progress(30, 120)
    assertEquals(TaskState.Running(30, 120), only.state)
    tasks.remove(only.id)
    val share = TaskRun.begin(tasks, TaskKind.Share, 2, "")
    share.progress(30, 120)
    assertEquals(TaskState.Running(250, 2_000), only.state)
    share.done()
    assertEquals(TaskState.Running(1_000, 2_000), only.state)
    share.progress(1, null)
    share.done()
    assertEquals(TaskState.Running(2_000, 2_000), only.state)
    share.end()
    assertEquals(TaskState.Done(), only.state)
  }

  @Test
  fun `at sign-out what is under way ends and nothing that was told of it is left`() = runTest {
    val scope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[kotlinx.coroutines.Job]))
    val job = TaskRun.start(scope, tasks, TaskKind.Share, 2, "holiday", { AppError.Bug(it) }) { awaitCancellation() }
    TaskRun.begin(tasks, TaskKind.Download, 1, "alice.jpg").end()
    tasks.clear()
    assertEquals(emptyMap<TaskId, TaskProgress>(), tasks.tasks.value)
    job.join()
    assertTrue(job.isCancelled)
    // What the cancelled one says of itself as it ends does not bring it back.
    assertEquals(emptyMap<TaskId, TaskProgress>(), tasks.tasks.value)
    scope.cancel()
  }

  @Test
  fun `what is started can be cancelled, until it has ended`() = runTest {
    val scope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[kotlinx.coroutines.Job]))
    val job = TaskRun.start(scope, tasks, TaskKind.Share, 2, "", { AppError.Bug(it) }) { awaitCancellation() }
    assertTrue(tasks.canCancel(only.id))
    tasks.cancel(only.id)
    job.join()
    assertTrue(job.isCancelled)
    assertEquals(TaskState.Cancelled, only.state)
    assertFalse(tasks.canCancel(only.id))
    val failing = TaskRun.start(scope, tasks, TaskKind.Share, 2, "failing", { AppError.DeviceFull }) { error("full") }
    failing.join()
    val failed = tasks.tasks.value.values.single { it.label == "failing" }
    assertEquals(TaskState.Failed(AppError.DeviceFull), failed.state)
    assertFalse(tasks.canCancel(failed.id))
    scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
  }

  @Test
  fun `only the last ones that ended stay, and an upload until it is removed`() {
    val running = TaskRun.begin(tasks, TaskKind.Bulk, 1, "running")
    tasks.put(TaskProgress(TaskId(TaskKind.Upload, "u"), "upload", TaskState.Done()))
    repeat(60) { TaskRun.begin(tasks, TaskKind.Bulk, 1, "$it").end() }
    assertEquals(TaskRun.KEPT + 2, tasks.tasks.value.size)
    assertTrue(running.id in tasks.tasks.value)
    assertEquals("59", tasks.tasks.value.values.last().label)
    assertTrue(TaskId(TaskKind.Upload, "u") in tasks.tasks.value)
  }
}
