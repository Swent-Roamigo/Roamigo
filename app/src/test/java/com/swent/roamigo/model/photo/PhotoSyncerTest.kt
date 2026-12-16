// Implemented with assistance from Claude (Anthropic).
package com.swent.roamigo.model.photo

import com.swent.roamigo.model.sync.SentWorkLog
import com.swent.roamigo.model.sync.TripSentWork
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class PhotoSyncerTest {
  @get:Rule val folder = TemporaryFolder()

  private val queue = InMemoryPhotoQueue()
  private val uploader = FakePhotoUploader()
  private var userId: String? = "u1"
  private lateinit var files: PhotoFileStore
  private lateinit var syncer: PhotoSyncer
  private val sent = SentWorkLog()

  private fun create() {
    files = PhotoFileStore(folder.newFolder())
    syncer = PhotoSyncer(queue, files, uploader, { userId }, sent)
  }

  /** Saves a photo as the camera and the repository would: its file exists and it is queued. */
  private suspend fun save(
      id: String,
      owner: String = "u1",
      status: PhotoUploadStatus = PhotoUploadStatus.WAITING,
      tripId: String = "t1",
  ): File {
    val photo = pendingPhoto(id, tripId = tripId, userId = owner, status = status)
    val file = files.fileOf(photo)
    file.writeText("jpeg")
    queue.add(photo)
    return file
  }

  @Test
  fun uploadsAPhotoThenForgetsItAndDeletesItsFile() = runTest {
    create()
    val file = save("a")

    val retryLater = syncer.sync()

    assertEquals(listOf("a"), uploader.uploaded)
    assertFalse(retryLater)
    assertEquals(emptyList<PendingPhoto>(), queue.current)
    assertFalse(file.exists())
  }

  @Test
  fun countsOnlyTheUploadedPhotosOfEachTrip() = runTest {
    create()
    save("a")
    save("b")
    save("c", tripId = "t2")
    save("other", owner = "u2")
    uploader.failure = { if (it.id == "b") IOException("offline") else null }

    syncer.sync()

    assertEquals(TripSentWork(photos = 1), sent.take("u1", "t1"))
    assertEquals(TripSentWork(photos = 1), sent.take("u1", "t2"))
    assertEquals(null, sent.take("u2", "t1"))
  }

  @Test
  fun countsEveryConfirmedPhotoAndKeepsTheFailedOneForTheNextRound() = runTest {
    create()
    save("a")
    save("b")
    save("c")
    save("refused")
    uploader.failure = {
      if (it.id == "refused") PhotoUploadException("not a member", retryable = false) else null
    }

    syncer.sync()

    assertEquals(TripSentWork(photos = 3), sent.take("u1", "t1"))
    assertEquals(
        listOf("refused" to PhotoUploadStatus.FAILED),
        queue.current.map { it.id to it.status },
    )
  }

  @Test
  fun aStoppedUploadCountsNothing() = runTest {
    create()
    save("a")
    uploader.onUpload = { awaitCancellation() }

    val job = launch { syncer.sync() }
    runCurrent()
    job.cancelAndJoin()

    assertEquals(null, sent.take("u1", "t1"))
  }

  @Test
  fun uploadsPhotosInTheOrderTheyWereSaved() = runTest {
    create()
    listOf("c", "a", "b").forEach { save(it) }

    syncer.sync()

    assertEquals(listOf("c", "a", "b"), uploader.uploaded)
  }

  @Test
  fun showsThePhotoAsUploadingWhileItIsSent() = runTest {
    create()
    save("a")
    var statusDuringUpload: PhotoUploadStatus? = null
    uploader.onUpload = { statusDuringUpload = queue.current.single().status }

    syncer.sync()

    assertEquals(PhotoUploadStatus.UPLOADING, statusDuringUpload)
  }

  @Test
  fun doesNothingWhenNobodyIsSignedIn() = runTest {
    create()
    save("a")
    userId = null

    val retryLater = syncer.sync()

    assertFalse(retryLater)
    assertEquals(emptyList<String>(), uploader.uploaded)
    assertEquals(1, queue.current.size)
  }

  @Test
  fun leavesAnotherUsersPhotosUntilTheirOwnerSignsIn() = runTest {
    create()
    val others = save("theirs", owner = "u2")
    save("mine")

    syncer.sync()

    assertEquals(listOf("mine"), uploader.uploaded)
    assertEquals(listOf("theirs"), queue.current.map { it.id })
    assertTrue(others.exists())

    userId = "u2"
    syncer.sync()

    assertEquals(listOf("mine", "theirs"), uploader.uploaded)
  }

  @Test
  fun keepsAFailedPhotoAndAsksForARetryLater() = runTest {
    create()
    val file = save("a")
    uploader.failure = { PhotoUploadException("offline", retryable = true) }

    val retryLater = syncer.sync()

    assertTrue(retryLater)
    assertEquals(PhotoUploadStatus.FAILED, queue.current.single().status)
    assertTrue(file.exists())
  }

  @Test
  fun keepsARefusedPhotoButDoesNotAskForARetry() = runTest {
    create()
    save("a")
    uploader.failure = { PhotoUploadException("not a member", retryable = false) }

    val retryLater = syncer.sync()

    assertFalse(retryLater)
    assertEquals(PhotoUploadStatus.FAILED, queue.current.single().status)
  }

  @Test
  fun treatsAnIoFailureAsOneThatMayGoAway() = runTest {
    create()
    save("a")
    uploader.failure = { IOException("reset") }

    val retryLater = syncer.sync()

    assertTrue(retryLater)
    assertEquals(PhotoUploadStatus.FAILED, queue.current.single().status)
  }

  @Test
  fun marksAPhotoFailedWhenTheUploadBreaksUnexpectedly() = runTest {
    create()
    val file = save("a")
    uploader.failure = { IllegalStateException("encoder broke") }

    val retryLater = syncer.sync()

    // Left as UPLOADING, the photo would look busy on screen with nothing running.
    assertEquals(PhotoUploadStatus.FAILED, queue.current.single().status)
    assertTrue(retryLater)
    assertTrue(file.exists())
  }

  @Test
  fun goesOnWithTheNextPhotoAfterAnUnexpectedFailure() = runTest {
    create()
    listOf("a", "b", "c").forEach { save(it) }
    uploader.failure = { if (it.id == "b") IllegalStateException("boom") else null }

    syncer.sync()

    assertEquals(listOf("a", "c"), uploader.uploaded)
    assertEquals(listOf("b"), queue.current.map { it.id })
  }

  @Test
  fun goesOnWithTheNextPhotoAfterAFailure() = runTest {
    create()
    listOf("a", "b", "c").forEach { save(it) }
    uploader.failure = { if (it.id == "b") PhotoUploadException("boom") else null }

    val retryLater = syncer.sync()

    assertEquals(listOf("a", "c"), uploader.uploaded)
    assertTrue(retryLater)
    assertEquals(listOf("b"), queue.current.map { it.id })
  }

  @Test
  fun aRefusalAndATransientFailureTogetherStillAskForARetry() = runTest {
    create()
    save("refused")
    save("flaky")
    uploader.failure = { PhotoUploadException("x", retryable = it.id == "flaky") }

    assertTrue(syncer.sync())
  }

  @Test
  fun triesAFailedPhotoAgainOnTheNextRound() = runTest {
    create()
    save("a", status = PhotoUploadStatus.FAILED)

    syncer.sync()

    assertEquals(listOf("a"), uploader.uploaded)
  }

  @Test
  fun takesUpAPhotoLeftUploadingByAProcessThatWasKilled() = runTest {
    create()
    save("a", status = PhotoUploadStatus.UPLOADING)

    syncer.sync()

    assertEquals(listOf("a"), uploader.uploaded)
  }

  @Test
  fun forgetsAPhotoWhoseFileIsGone() = runTest {
    create()
    queue.add(pendingPhoto("ghost"))
    save("a")

    assertFalse(syncer.sync())

    assertEquals(listOf("a"), uploader.uploaded)
    assertEquals(emptyList<PendingPhoto>(), queue.current)
  }

  @Test
  fun aStoppedUploadLeavesThePhotoWaitingAndRethrows() = runTest {
    create()
    val file = save("a")
    uploader.onUpload = { awaitCancellation() }

    val job = launch { syncer.sync() }
    runCurrent()
    assertEquals(PhotoUploadStatus.UPLOADING, queue.current.single().status)
    job.cancelAndJoin()

    assertTrue(job.isCancelled)
    assertEquals(PhotoUploadStatus.WAITING, queue.current.single().status)
    assertTrue(file.exists())
  }

  @Test
  fun neverRunsTwoRoundsAtOnce() = runTest {
    create()
    save("a")
    val started = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    uploader.onUpload = {
      started.complete(Unit)
      release.await()
    }

    val first = launch { syncer.sync() }
    runCurrent()
    started.await()
    val second = launch { syncer.sync() }
    runCurrent()
    release.complete(Unit)
    advanceUntilIdle()

    assertTrue(first.isCompleted && second.isCompleted)
    // The second round waited for the first, found nothing left, and did not send the photo again.
    assertEquals(listOf("a"), uploader.uploaded)
  }
}
