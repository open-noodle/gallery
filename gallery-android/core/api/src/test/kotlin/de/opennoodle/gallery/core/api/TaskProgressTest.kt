package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AppError
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskProgressTest {
  private val tasks = TaskProgress()
  private val only get() = tasks.tasks.value.single()

  @Test
  fun `a task counts what is done, half done and failed, and ends as it went`() {
    val task = tasks.begin(TaskKind.Download, 4, name = "a.jpg")
    assertEquals(0.0, only.fraction, 0.0)
    task.progress(0.5)
    assertEquals(0.125, only.fraction, 0.0001)
    task.done()
    assertEquals(0.25, only.fraction, 0.0001)
    task.failed(AppError.Gone)
    task.failed(AppError.Offline, 2)
    assertEquals(1.0, only.fraction, 0.0001)
    assertEquals("the first reason", AppError.Gone, only.error)
    assertTrue(only.isRunning)
    task.end()
    assertEquals(TaskState.Failed, only.state)
    task.done(9)
    assertEquals("what has ended stays as it was", 1, only.done)
  }

  @Test
  fun `one that went well, and one that was cancelled`() = runTest {
    tasks.begin(TaskKind.Action, 1, ActionVerb.Archive).apply { done() }.end()
    assertEquals(TaskState.Done, only.state)
    tasks.dismiss(only.id)
    val job = launch(start = CoroutineStart.UNDISPATCHED) { awaitCancellation() }
    val task = tasks.begin(TaskKind.Share, 2).also { it.endsWith(job) }
    assertTrue(tasks.canCancel(task.id))
    tasks.cancel(task.id)
    job.join()
    assertTrue(job.isCancelled)
    task.end(cancelled = true)
    assertEquals(TaskState.Cancelled, only.state)
    assertFalse(tasks.canCancel(task.id))
    task.endsWith(job)
    assertFalse("it had ended before that", tasks.canCancel(task.id))
  }

  @Test
  fun `what runs is not dismissed, and only the last ones that ended stay`() {
    val running = tasks.begin(TaskKind.Upload, 1)
    tasks.dismiss(running.id)
    assertEquals(1, tasks.tasks.value.size)
    repeat(60) { tasks.begin(TaskKind.Action, 1).end() }
    assertEquals(51, tasks.tasks.value.size)
    assertTrue(tasks.tasks.value.first().isRunning)
    assertEquals(61, tasks.tasks.value.last().id)
  }
}
