package de.opennoodle.gallery.feature.incoming

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class IncomingModelTest {
  @get:Rule
  val folder = TemporaryFolder()

  /** The uploader as the app has it: requests by path, and what became of them. */
  private class Uploads : IncomingUploads {
    val asked = mutableListOf<Pair<SharedUpload, Target?>>()
    val cancelled = mutableListOf<String>()
    override val states = MutableStateFlow<Map<String, UploadState>>(emptyMap())

    override suspend fun request(files: List<SharedUpload>, target: Target?): List<String> = files.map {
      asked += it to target
      "${asked.size}".also { id -> states.update { all -> all + (id to UploadState.Waiting) } }
    }

    override suspend fun cancel(tasks: List<String>) {
      cancelled += tasks
      states.update { it - tasks.toSet() }
    }

    fun set(task: String, state: UploadState?) = states.update { if (state == null) it - task else it + (task to state) }
  }

  private val uploads = Uploads()
  private val online = MutableStateFlow(true)
  private val mayUpload = MutableStateFlow(true)
  private val store by lazy { BatchStore(folder.root) }
  private val album = Target(Target.Kind.Album, "a1", "Holidays")

  /** Three handed over: two photos and a document. */
  private fun handedOver(): Batch {
    val batch = store.create(Purpose.Upload)
    store.fileOf(batch.id, 0)!!.writeText("a")
    store.fileOf(batch.id, 1)!!.writeText("b")
    return batch.also { store.save(it) }
  }

  private fun ready(batch: Batch) = batch.copy(
    files = listOf(IncomingFile(0, "a.jpg", "image/jpeg", 1), IncomingFile(1, "b.mp4", "video/mp4", 1), IncomingFile(2, "c.pdf", "", null, Problem.NotMedia)),
    ready = true,
  ).also(store::save)

  private fun TestScope.model(id: String, scope: CoroutineScope = backgroundScope) =
    IncomingModel(scope, store, uploads, id, online, mayUpload, { 7 }, kotlin.coroutines.EmptyCoroutineContext).also { runCurrent() }

  @Test
  fun `files are got ready first, then what can go is offered, and what cannot says why`() = runTest(StandardTestDispatcher()) {
    val batch = handedOver()
    // The first is copied, the second is being copied.
    store.save(batch.copy(files = listOf(IncomingFile(0, "a.jpg", "image/jpeg", 1))))
    val model = model(batch.id)
    assertEquals(Phase.Preparing, model.state.value!!.phase)
    model.upload()
    runCurrent()
    assertEquals("nothing goes before it is ready", 0, uploads.asked.size)
    ready(batch)
    runCurrent()
    val state = model.state.value!!
    assertEquals(Phase.Choosing, state.phase)
    assertEquals(2, state.uploadable)
    assertEquals(Problem.NotMedia, state.rows[2].file.problem)
  }

  @Test
  fun `each file that can go is asked for once, into what was chosen, from its copy`() = runTest(StandardTestDispatcher()) {
    val batch = ready(handedOver())
    val model = model(batch.id)
    model.choose(album)
    model.upload()
    model.upload()
    runCurrent()
    assertEquals(
      listOf(SharedUpload(store.fileOf(batch.id, 0)!!.path, "a.jpg", false, 7) to album, SharedUpload(store.fileOf(batch.id, 1)!!.path, "b.mp4", true, 7) to album),
      uploads.asked,
    )
    model.choose(null)
    runCurrent()
    assertEquals("what is on its way stays where it goes", album, model.state.value!!.batch.target)
    assertEquals(Phase.Uploading, model.state.value!!.phase)
  }

  @Test
  fun `progress is each file's own, and it is over when every one has ended`() = runTest(StandardTestDispatcher()) {
    val batch = ready(handedOver())
    val model = model(batch.id)
    model.upload()
    runCurrent()
    uploads.set("1", UploadState.Running(.5f))
    runCurrent()
    assertEquals(listOf(UploadState.Running(.5f), UploadState.Waiting, null), model.state.value!!.rows.map { it.upload })
    uploads.set("1", UploadState.Uploaded)
    uploads.set("2", UploadState.Failed("too large"))
    runCurrent()
    val state = model.state.value!!
    assertEquals(Phase.Over, state.phase)
    assertEquals(1, state.uploaded)
    model.retry()
    runCurrent()
    assertEquals(listOf("2"), uploads.cancelled)
    assertEquals("only the failed one again", "b.mp4", uploads.asked.last().first.name)
    assertEquals(UploadState.Waiting, model.state.value!!.rows[1].upload)
  }

  @Test
  fun `nothing goes where nobody may upload, and offline it waits for the server`() = runTest(StandardTestDispatcher()) {
    val batch = ready(handedOver())
    val model = model(batch.id)
    mayUpload.value = false
    runCurrent()
    assertFalse(model.state.value!!.mayUpload)
    model.upload()
    runCurrent()
    assertEquals(0, uploads.asked.size)
    mayUpload.value = true
    online.value = false
    runCurrent()
    assertFalse(model.state.value!!.online)
    model.upload()
    runCurrent()
    assertEquals("the uploader waits for the server; nothing is lost", 2, uploads.asked.size)
  }

  @Test
  fun `after the process, the page is where it was, and an end nobody saw is not called uploaded`() = runTest(StandardTestDispatcher()) {
    val batch = ready(handedOver())
    val first = CoroutineScope(coroutineContext + kotlinx.coroutines.Job())
    model(batch.id, first).upload()
    runCurrent()
    first.cancel()
    uploads.set("1", null)
    uploads.set("2", UploadState.Failed(null))
    val again = model(batch.id)
    assertEquals(listOf(UploadState.Unknown, UploadState.Failed(null), null), again.state.value!!.rows.map { it.upload })
    again.upload()
    runCurrent()
    assertEquals("asked for is asked for", 2, uploads.asked.size)
  }

  @Test
  fun `leaving the page lets uploads go on, then the copies go, and nothing failed stays asked for`() = runTest(StandardTestDispatcher()) {
    val batch = ready(handedOver())
    val keeper = IncomingKeeper(backgroundScope, store, uploads).also { it.start() }
    val model = model(batch.id)
    model.upload()
    runCurrent()
    uploads.set("2", UploadState.Failed(null))
    model.close()
    runCurrent()
    assertEquals(listOf("2"), uploads.cancelled)
    assertTrue("still on its way", store.fileOf(batch.id, 0)!!.exists())
    uploads.set("1", UploadState.Uploaded)
    runCurrent()
    assertNull(store.read(batch.id))
    assertNull(model.state.value)
    keeper.toString()
  }

  @Test
  fun `an uploaded copy is not kept, and the page still says it was uploaded`() = runTest(StandardTestDispatcher()) {
    val batch = ready(handedOver())
    IncomingKeeper(backgroundScope, store, uploads).start()
    val model = model(batch.id)
    model.upload()
    runCurrent()
    uploads.set("1", UploadState.Uploaded)
    runCurrent()
    assertFalse(store.fileOf(batch.id, 0)!!.exists())
    uploads.set("1", null)
    runCurrent()
    assertEquals(UploadState.Uploaded, model(batch.id).state.value!!.rows[0].upload)
  }

  @Test
  fun `leaving before anything was asked for takes the copies with it at once`() = runTest(StandardTestDispatcher()) {
    val batch = ready(handedOver())
    model(batch.id).close()
    runCurrent()
    assertNull(store.read(batch.id))
  }
}
