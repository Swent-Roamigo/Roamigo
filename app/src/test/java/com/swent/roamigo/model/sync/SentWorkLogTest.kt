// AI assistance was used for implementation support.
package com.swent.roamigo.model.sync

import com.swent.roamigo.model.trip.activity.ActivityOperationId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SentWorkLogTest {
  private val log = SentWorkLog()

  @Test
  fun takeReportsExactlyTheChangesAndPhotosRecordedForTheTrip() {
    repeat(3) { log.recordActivityChange("owner", "t1", "change$it") }
    repeat(2) { log.recordPhoto("owner", "t1", "photo$it") }

    assertEquals(
        sentEdits("change0", "change1", "change2", tripId = "t1", photos = 2),
        log.take("owner", "t1"),
    )
  }

  @Test
  fun eachAccountAndTripKeepsItsOwnCount() {
    log.recordActivityChange("owner", "t1", "a")
    log.recordPhoto("owner", "t2", "p")
    log.recordActivityChange("guest", "t1", "a")
    log.recordPhoto("guest", "t1", "p")

    assertEquals(sentEdits("a", tripId = "t1"), log.take("owner", "t1"))
    assertEquals(TripSentWork(photos = 1), log.take("owner", "t2"))
    assertEquals(
        sentEdits("a", userId = "guest", tripId = "t1", photos = 1),
        log.take("guest", "t1"),
    )
    assertNull(log.take("guest", "t2"))
  }

  @Test
  fun takingForgetsTheCountSoItIsReportedOnceAndANewPassStartsFromZero() {
    log.recordPhoto("owner", "t1", "p1")
    log.recordPhoto("owner", "t1", "p2")

    assertEquals(TripSentWork(photos = 2), log.take("owner", "t1"))
    assertNull(log.take("owner", "t1"))

    log.recordActivityChange("owner", "t1", "a")
    assertEquals(sentEdits("a", tripId = "t1"), log.take("owner", "t1"))
  }

  @Test
  fun anItemSentAgainAfterAnInterruptedPassIsCountedOnce() {
    // The pass stopped after the server confirmed them but before the queue was updated.
    log.recordActivityChange("owner", "t1", "edit")
    log.recordPhoto("owner", "t1", "p1")
    log.recordActivityChange("owner", "t1", "edit")
    log.recordPhoto("owner", "t1", "p1")

    assertEquals(sentEdits("edit", tripId = "t1", photos = 1), log.take("owner", "t1"))
  }

  @Test
  fun confirmationsNotShownYetAddUp() {
    assertEquals(
        sentEdits("a", "b", "c", photos = 1),
        sentEdits("a") + sentEdits("a", "b", "c", photos = 1),
    )
  }

  @Test
  fun aPhotoOnlyConfirmationKeepsTheActivityIdsAlreadyBeingShown() {
    assertEquals(sentEdits("edit", photos = 2), sentEdits("edit") + TripSentWork(photos = 2))
  }

  @Test
  fun confirmationsFromDifferentAccountsOrTripsAreNeverCombined() {
    val previous = sentEdits("old", photos = 3)
    val differentAccount = sentEdits("new", userId = "guest", photos = 1)
    val differentTrip = sentEdits("new", tripId = "another-trip", photos = 1)

    assertEquals(differentAccount, previous + differentAccount)
    assertEquals(differentTrip, previous + differentTrip)
  }

  @Test
  fun creationAndEditIdsUseSeparateKeySpaces() {
    log.recordActivityChange("owner", "t1", "same", isCreation = true)
    log.recordActivityChange("owner", "t1", "same")
    assertEquals(
        setOf(ActivityOperationId("same", true), ActivityOperationId("same", false)),
        log.take("owner", "t1")?.activityConfirmation?.operations,
    )
  }

  @Test
  fun nothingRecordedTakesNothing() {
    assertNull(log.take("owner", "t1"))
  }
}
