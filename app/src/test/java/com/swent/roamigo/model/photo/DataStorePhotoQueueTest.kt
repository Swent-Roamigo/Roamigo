// Implemented with assistance from Claude (Anthropic) and OpenAI Codex.
package com.swent.roamigo.model.photo

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class DataStorePhotoQueueTest {
  @get:Rule val folder = TemporaryFolder()

  private val dispatcher = StandardTestDispatcher()
  private val testScope = TestScope(dispatcher)
  private var scope = CoroutineScope(SupervisorJob() + dispatcher)
  private lateinit var file: File
  private lateinit var store: DataStore<Preferences>
  private lateinit var queue: DataStorePhotoQueue

  @Before
  fun setUp() {
    file = File(folder.newFolder(), "photos.preferences_pb")
    store = PreferenceDataStoreFactory.create(scope = scope) { file }
    queue = DataStorePhotoQueue(store)
  }

  @After fun tearDown() = closeStore()

  private fun closeStore() {
    scope.cancel()
    // Cancel and drain on one thread so DataStore's synchronous file-release callback finishes
    // before reopening the file or deleting the temporary directory.
    dispatcher.scheduler.advanceUntilIdle()
    check(scope.coroutineContext.job.isCompleted) {
      "DataStore scope did not finish after draining"
    }
  }

  @Test
  fun isEmptyAtFirst() = testScope.runTest { assertEquals(emptyList<PendingPhoto>(), queue.all()) }

  @Test
  fun keepsPhotosInTheOrderTheyWereAdded() = testScope.runTest {
    val photos = listOf(pendingPhoto("b"), pendingPhoto("a"), pendingPhoto("c"))
    photos.forEach { queue.add(it) }

    assertEquals(photos, queue.all())
  }

  @Test
  fun addingAnIdTwiceReplacesThePhoto() = testScope.runTest {
    queue.add(pendingPhoto("a", takenAtMillis = 1))
    queue.add(pendingPhoto("a", takenAtMillis = 2))

    assertEquals(listOf(pendingPhoto("a", takenAtMillis = 2)), queue.all())
  }

  @Test
  fun keepsEveryFieldIncludingThePosition() = testScope.runTest {
    val photo =
        pendingPhoto(
            "a",
            tripId = "trip",
            userId = "user",
            status = PhotoUploadStatus.FAILED,
            takenAtMillis = 1_700_000_000_123,
            latitude = 46.5191,
            longitude = -6.5668,
        )
    queue.add(photo)

    assertEquals(photo, queue.all().single())
  }

  @Test
  fun keepsAMissingPositionMissing() = testScope.runTest {
    queue.add(pendingPhoto("a"))

    val saved = queue.all().single()
    assertNull(saved.latitude)
    assertNull(saved.longitude)
  }

  @Test
  fun keepsFieldsThatContainTheSeparators() = testScope.runTest {
    val photo = pendingPhoto("a\tb", tripId = "trip\nid", userId = "ü ser/%")
    queue.add(photo)

    assertEquals(listOf(photo), queue.all())
  }

  @Test
  fun changesTheStatusOfOnePhotoOnly() = testScope.runTest {
    queue.add(pendingPhoto("a"))
    queue.add(pendingPhoto("b"))

    queue.setStatus("a", PhotoUploadStatus.UPLOADING)

    assertEquals(
        listOf(PhotoUploadStatus.UPLOADING, PhotoUploadStatus.WAITING),
        queue.all().map { it.status },
    )
  }

  @Test
  fun changingTheStatusOfAnUnknownPhotoDoesNothing() = testScope.runTest {
    queue.add(pendingPhoto("a"))

    queue.setStatus("missing", PhotoUploadStatus.FAILED)

    assertEquals(listOf(pendingPhoto("a")), queue.all())
  }

  @Test
  fun removesOnePhotoOnly() = testScope.runTest {
    queue.add(pendingPhoto("a"))
    queue.add(pendingPhoto("b"))

    queue.remove("a")

    assertEquals(listOf("b"), queue.all().map { it.id })
  }

  @Test
  fun removingAnUnknownPhotoDoesNothing() = testScope.runTest {
    queue.add(pendingPhoto("a"))

    queue.remove("missing")

    assertEquals(listOf("a"), queue.all().map { it.id })
  }

  @Test
  fun observesOnlyTheTripsPhotos() = testScope.runTest {
    queue.add(pendingPhoto("a", tripId = "t1"))
    queue.add(pendingPhoto("b", tripId = "t2"))

    assertEquals(listOf("a"), queue.observe("t1").first().map { it.id })
    assertEquals(emptyList<PendingPhoto>(), queue.observe("none").first())
  }

  @Test
  fun observingFollowsChangesAndSkipsRepeatedLists() = testScope.runTest {
    val emissions = Channel<List<String>>(Channel.UNLIMITED)
    backgroundScope.launch { queue.observe("t1").collect { emissions.send(it.map { p -> p.id }) } }
    suspend fun next() = withTimeout(5_000) { emissions.receive() }

    assertEquals(emptyList<String>(), next())
    queue.add(pendingPhoto("a", tripId = "t1"))
    assertEquals(listOf("a"), next())
    // Let the observer process the other trip's update before changing its own trip.
    queue.add(pendingPhoto("b", tripId = "t2"))
    runCurrent()
    queue.add(pendingPhoto("c", tripId = "t1"))
    assertEquals(listOf("a", "c"), next())
  }

  @Test
  fun survivesARestart() = testScope.runTest {
    val photo =
        pendingPhoto(
            "a",
            tripId = "alps-trip",
            userId = "photographer",
            status = PhotoUploadStatus.FAILED,
            takenAtMillis = 1_700_000_000_123,
            latitude = 46.5191,
            longitude = 6.5668,
        )
    queue.add(photo)
    closeStore()

    scope = CoroutineScope(SupervisorJob() + dispatcher)
    val reopened = DataStorePhotoQueue(PreferenceDataStoreFactory.create(scope = scope) { file })

    assertEquals(listOf(photo), reopened.all())
  }

  @Test
  fun skipsLinesItCannotRead() = testScope.runTest {
    val good = pendingPhoto("good")
    queue.add(good)
    store.edit { preferences ->
      val key = stringPreferencesKey("pending_photos")
      val valid = preferences[key].orEmpty()
      val fields = valid.split("\t")
      val badTime = fields.toMutableList().also { it[4] = "yesterday" }.joinToString("\t")
      val badStatus = fields.toMutableList().also { it[7] = "LOST" }.joinToString("\t")
      preferences[key] = listOf(valid, "too\tfew", badTime, badStatus, "").joinToString("\n")
    }

    assertEquals(listOf(good), queue.all())
  }

  @Test
  fun skipsALineWithBrokenEncodingAndKeepsTheOthers() = testScope.runTest {
    val first = pendingPhoto("first")
    val last = pendingPhoto("last")
    queue.add(first)
    queue.add(last)
    store.edit { preferences ->
      val key = stringPreferencesKey("pending_photos")
      val (firstLine, lastLine) = preferences[key].orEmpty().lines()
      // A '%' that is not followed by two hex digits cannot be decoded.
      val broken = firstLine.split("\t").toMutableList().also { it[0] = "50%" }.joinToString("\t")
      preferences[key] = listOf(firstLine, broken, lastLine).joinToString("\n")
    }

    assertEquals(listOf(first, last), queue.all())
  }
}
