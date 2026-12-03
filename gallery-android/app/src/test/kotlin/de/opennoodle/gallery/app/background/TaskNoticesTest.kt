package de.opennoodle.gallery.app.background

import de.opennoodle.gallery.core.api.TaskId
import de.opennoodle.gallery.core.api.TaskKind
import de.opennoodle.gallery.core.api.TaskProgress
import de.opennoodle.gallery.core.api.TaskState
import de.opennoodle.gallery.core.model.AppError
import org.junit.Assert.assertEquals
import org.junit.Test

/** What is told outside the app of downloads and long changes (appendix A, slices 10 and 16), and after the process ended. */
class TaskNoticesTest {
  private fun task(kind: TaskKind, state: TaskState, label: String = "IMG_1.jpg") = TaskProgress(TaskId(kind, "a"), label, state)

  @Test
  fun `each download has one, from its start to how it ended`() {
    assertEquals(TaskNotice.Downloading("IMG_1.jpg", 10, 100), noticeOf(task(TaskKind.Download, TaskState.Running(10, 100)), 0, 0))
    assertEquals(TaskNotice.Downloaded("IMG_1.jpg"), noticeOf(task(TaskKind.Download, TaskState.Done()), 0, 0))
    assertEquals(TaskNotice.DownloadFailed("IMG_1.jpg"), noticeOf(task(TaskKind.Download, TaskState.Failed(AppError.DeviceFull)), 0, 0))
    assertEquals("cancelled by the user: it goes", TaskNotice.None, noticeOf(task(TaskKind.Download, TaskState.Cancelled), 0, 0))
  }

  @Test
  fun `a change of photos is told once it takes a while, and goes when it ends`() {
    val running = task(TaskKind.Bulk, TaskState.Running(3, 500), "")
    assertEquals(TaskNotice.None, noticeOf(running, since = 1_000, now = 1_000 + CHANGES_AFTER - 1))
    assertEquals(TaskNotice.Changing(500, 3), noticeOf(running, since = 1_000, now = 1_000 + CHANGES_AFTER))
    assertEquals(TaskNotice.None, noticeOf(task(TaskKind.Bulk, TaskState.Done(), ""), since = 0, now = 60_000))
  }

  @Test
  fun `uploads are backup's and shares wait in the app`() {
    assertEquals(TaskNotice.None, noticeOf(task(TaskKind.Upload, TaskState.Running(1, 2)), 0, 60_000))
    assertEquals(TaskNotice.None, noticeOf(task(TaskKind.Share, TaskState.Running(1, 2)), 0, 60_000))
  }

  @Test
  fun `what a process before left running is said to have stopped, and nothing else`() {
    val shown = listOf(
      ShownNotice("old", 1, CHANNEL, ongoing = true), ShownNotice("done", 1, CHANNEL, ongoing = false), ShownNotice(null, 4, "backup", ongoing = true),
      ShownNotice("mine", 1, CHANNEL, ongoing = true),
    )
    assertEquals(listOf("old"), stale(shown, setOf("mine")).map { it.tag })
  }
}
