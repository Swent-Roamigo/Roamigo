// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip.activity

import com.google.firebase.Timestamp
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.trip.Activity
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

class ConfirmedActivityChangeTrackerTest {
  private val draft =
      ActivityDraft(
          "Museum",
          "",
          TripLocation(48.86, 2.34, "Paris", "FR"),
          Instant.parse("2026-12-10T14:00:00Z"),
          null,
      )
  private val museum = activity("museum")
  private val tracker = ConfirmedActivityChangeTracker()

  @Test
  fun waitingChangesArePendingAndRejectedOnesAreNot() {
    val waiting = change("museum", "edit")
    val rejected = change("museum", "refused", ActivityCreationStatus.AccessRejected)

    assertEquals(listOf(waiting), tracker.pendingFrom(listOf(waiting, rejected), listOf(museum)))
    assertEquals(emptyList<QueuedActivityChange>(), tracker.pendingFrom(listOf(rejected), null))
  }

  @Test
  fun aConfirmedEditStaysPendingUntilTheReadChanges() {
    val waiting = change("museum", "edit")
    val confirmed = waiting.copy(status = ActivityCreationStatus.Confirmed)
    tracker.pendingFrom(listOf(waiting), listOf(museum))

    assertEquals(listOf(confirmed), tracker.pendingFrom(listOf(confirmed), listOf(museum)))
    assertEquals(listOf(confirmed), tracker.pendingFrom(listOf(confirmed), listOf(museum)))
    val serverCopy = listOf(museum.copy(name = "Renamed"))
    assertEquals(
        emptyList<QueuedActivityChange>(),
        tracker.pendingFrom(listOf(confirmed), serverCopy),
    )
  }

  @Test
  fun anEditConfirmedBeforeItWasSeenWaitingIsAlreadyInTheRead() {
    val confirmed = change("museum", "edit", ActivityCreationStatus.Confirmed)

    assertEquals(
        emptyList<QueuedActivityChange>(),
        tracker.pendingFrom(listOf(confirmed), listOf(museum)),
    )
  }

  @Test
  fun anUnrelatedActivityChangingKeepsTheConfirmedEditPending() {
    val zoo = activity("zoo")
    val confirmed = confirmAfterWaiting(listOf(museum, zoo))

    val theirZoo = zoo.copy(name = "Their zoo")
    assertEquals(
        listOf(confirmed),
        tracker.pendingFrom(listOf(confirmed), listOf(museum, theirZoo)),
    )
  }

  @Test
  fun aServerCopyThatChangesBackDoesNotApplyTheEditAgain() {
    val confirmed = confirmAfterWaiting(listOf(museum))

    tracker.pendingFrom(listOf(confirmed), listOf(museum.copy(name = "Renamed")))
    assertEquals(
        emptyList<QueuedActivityChange>(),
        tracker.pendingFrom(listOf(confirmed), listOf(museum)),
    )
  }

  @Test
  fun anUnavailableReadKeepsTheConfirmedEdit() {
    val confirmed = confirmAfterWaiting(listOf(museum))

    tracker.pendingFrom(listOf(confirmed), null)
    assertEquals(listOf(confirmed), tracker.pendingFrom(listOf(confirmed), listOf(museum)))
  }

  @Test
  fun anOperationThatLeftTheQueueIsForgotten() {
    val confirmed = confirmAfterWaiting(listOf(museum))

    tracker.pendingFrom(emptyList(), listOf(museum))
    assertEquals(
        emptyList<QueuedActivityChange>(),
        tracker.pendingFrom(listOf(confirmed), listOf(museum)),
    )
  }

  @Test
  fun anEditCanBeForgottenWhenALaterServerSnapshotRemovesTheActivity() {
    val confirmed = change("museum", "edit", ActivityCreationStatus.Confirmed)
    assertEquals(
        emptyList<QueuedActivityChange>(),
        tracker.observedServerChanges(listOf(confirmed), listOf(museum)),
    )

    assertEquals(
        listOf(confirmed),
        tracker.observedServerChanges(listOf(confirmed), emptyList()),
    )
  }

  /** Shows the edit waiting, then confirmed on [shown], and returns the confirmed change. */
  private fun confirmAfterWaiting(shown: List<Activity>): QueuedActivityChange {
    val waiting = change("museum", "edit")
    val confirmed = waiting.copy(status = ActivityCreationStatus.Confirmed)
    tracker.pendingFrom(listOf(waiting), shown)
    assertEquals(listOf(confirmed), tracker.pendingFrom(listOf(confirmed), shown))
    return confirmed
  }

  private fun activity(id: String): Activity =
      draft.toActivity(id, "trip", "owner", Timestamp(1_800_000_000, 0))

  private fun change(
      activityId: String,
      operationId: String,
      status: ActivityCreationStatus = ActivityCreationStatus.Waiting,
  ) =
      QueuedActivityChange(
          QueuedActivityKey("owner", "trip", activityId),
          operationId,
          0,
          ActivityChange.Edit(draft.copy(name = "Renamed"), draft),
          status,
      )
}
