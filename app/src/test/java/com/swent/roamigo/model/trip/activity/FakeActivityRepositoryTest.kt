// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip.activity

import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.toFirebaseTimestamp
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.ActivityType
import com.swent.roamigo.model.trip.voting.Vote
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeActivityRepositoryTest {

  private val draft =
      ActivityDraft(
          name = "Visit EPFL",
          description = null,
          location = TripLocation(46.5197, 6.5668, "EPFL"),
          startTime = Instant.ofEpochSecond(1_900_000_000),
          endTime = null,
      )

  private val later = draft.startTime!!.plusSeconds(3600)

  @Test
  fun aRepositoryWithoutSavedChangesReportsNothingWaiting() = runBlocking {
    val repository = FakeActivityRepository(failure = IOException("unused"))
    assertEquals(ActivitySyncState(), repository.observeSyncState("trip").first())
  }

  // A creation's operation ID is its activity ID, so a dismissal must not be taken for a removal.
  @Test
  fun aRepositoryWithoutSavedChangesKeepsTheActivityWhoseIdIsDismissed() = runBlocking {
    val repository = FakeActivityRepository(currentUserId = "member")
    repository.createActivity("trip", "lunch", draft)

    repository.dismissSyncFailures("trip", setOf("lunch"))

    assertEquals(listOf("lunch"), repository.observeActivities("trip").first().map { it.uid })
  }

  @Test
  fun boundSuggestionRejectsWrongAuthorBeforeStoringEitherDocument() = runBlocking {
    val repository = FakeActivityRepository(currentUserId = "member")
    val result = runCatching {
      repository.createSuggestionWithVote("trip-1", "suggestion", draft, "other")
    }
    assertTrue(result.exceptionOrNull() is ActivityCreationException.PermissionDenied)
    assertTrue(repository.observeActivities("trip-1").first().isEmpty())
    val pair = repository.createSuggestionWithVote("trip-1", "suggestion", draft, "member")
    assertEquals("member", pair.activity.createdByUserId)
    assertEquals("member", pair.vote.createdByUserId)
  }

  @Test
  fun suggestionsWithOptionalSchedulesAreStoredAndObservedAlongsideAcceptedActivities() =
      runBlocking {
        val repository = FakeActivityRepository(currentUserId = "user-1")
        val itinerary = repository.createActivity("trip-1", "itinerary", draft)
        val unscheduled =
            repository.createSuggestionWithVote(
                "trip-1",
                "unscheduled",
                draft.copy(startTime = null),
                "user-1",
            )
        val startOnly = repository.createSuggestionWithVote("trip-1", "start-only", draft, "user-1")
        val end = draft.startTime!!.plusSeconds(3600)
        val scheduled =
            repository.createSuggestionWithVote(
                "trip-1",
                "scheduled",
                draft.copy(endTime = end),
                "user-1",
            )

        assertEquals(ActivityType.SUGGESTION, unscheduled.activity.activityType)
        assertEquals("user-1", unscheduled.activity.createdByUserId)
        assertNull(unscheduled.activity.startTime)
        assertNull(unscheduled.activity.endTime)
        assertNull(unscheduled.activity.description)
        assertEquals(draft.startTime.epochSecond, startOnly.activity.startTime?.seconds)
        assertNull(startOnly.activity.endTime)
        assertEquals(draft.startTime.epochSecond, scheduled.activity.startTime?.seconds)
        assertEquals(end.epochSecond, scheduled.activity.endTime?.seconds)
        assertEquals(
            listOf(itinerary, unscheduled.activity, startOnly.activity, scheduled.activity),
            repository.observeActivities("trip-1").first(),
        )
      }

  @Test
  fun concurrentSuggestionRetriesKeepTheOriginalDespiteDifferentDrafts() = runBlocking {
    val repository = FakeActivityRepository()

    val attempts =
        List(12) { index ->
              async(Dispatchers.Default) {
                repository.createSuggestionWithVote(
                    "trip-1",
                    "repeat",
                    draft.copy(name = "Place $index"),
                    "fake-user",
                )
              }
            }
            .awaitAll()

    assertEquals(listOf(attempts.first()), attempts.distinct())
    assertEquals(listOf(attempts.first().activity), repository.observeActivities("trip-1").first())
  }

  @Test
  fun invalidSuggestionDraftIsIgnoredOnlyWhenRetryingAnExistingSuggestion() = runBlocking {
    val repository = FakeActivityRepository()
    val original = repository.createSuggestionWithVote("trip-1", "id", draft, "fake-user")
    val invalid = draft.copy(name = " ")

    assertEquals(
        original,
        repository.createSuggestionWithVote("trip-1", "id", invalid, "fake-user"),
    )

    val error = runCatching {
      repository.createSuggestionWithVote("trip-1", "new", invalid, "fake-user")
    }
    val validation = error.exceptionOrNull() as ActivityCreationException.Validation
    assertEquals(listOf(ActivityDraftError.BlankName), validation.errors)
    assertEquals(listOf(original.activity), repository.observeActivities("trip-1").first())
  }

  @Test
  fun anotherAuthorCannotReuseASuggestionId() = runBlocking {
    val original =
        FakeActivityRepository(currentUserId = "alice")
            .createSuggestionWithVote("trip-1", "id", draft, "alice")
    val repository =
        FakeActivityRepository(
            listOf(original.activity),
            currentUserId = "bob",
            votes = listOf(original.vote),
        )

    val error = runCatching {
      repository.createSuggestionWithVote("trip-1", "id", draft.copy(name = " "), "bob")
    }

    assertTrue(error.exceptionOrNull() is ActivityCreationException.PermissionDenied)
    assertEquals(listOf(original.activity), repository.observeActivities("trip-1").first())
  }

  @Test
  fun createActivityCannotReuseAnExistingSuggestionId() = runBlocking {
    val suggestion =
        FakeActivityRepository()
            .createSuggestionWithVote("trip-1", "id", draft.copy(startTime = null), "fake-user")
    val repository = FakeActivityRepository(listOf(suggestion.activity))

    val error = runCatching { repository.createActivity("trip-1", "id", draft.copy(name = " ")) }

    assertTrue(error.exceptionOrNull() is ActivityCreationException.TypeConflict)
    assertEquals(listOf(suggestion.activity), repository.observeActivities("trip-1").first())
  }

  @Test
  fun createSuggestionCannotReuseAnExistingAcceptedActivityId() = runBlocking {
    val repository = FakeActivityRepository()
    val itinerary = repository.createActivity("trip-1", "id", draft)

    val error = runCatching {
      repository.createSuggestionWithVote("trip-1", "id", draft.copy(name = " "), "fake-user")
    }

    assertTrue(error.exceptionOrNull() is ActivityCreationException.TypeConflict)
    assertEquals(listOf(itinerary), repository.observeActivities("trip-1").first())
  }

  @Test
  fun suggestionCreationRejectsIdsThatCannotProduceAValidVoteId() = runBlocking {
    val repository = FakeActivityRepository()
    for (id in listOf(" ", ".", "..", "a/b", "__reserved__", "é".repeat(746))) {
      val error = runCatching {
        repository.createSuggestionWithVote("trip-1", id, draft, "fake-user")
      }
      assertTrue(error.exceptionOrNull() is IllegalArgumentException)
    }
    assertEquals(1500, initialSuggestionVoteId("a".repeat(1489)).toByteArray().size)
    assertTrue(repository.observeActivities("trip-1").first().isEmpty())
  }

  @Test
  fun suggestionCreationChecksAuthenticationBeforeValidatingIds() = runBlocking {
    val repository = FakeActivityRepository(currentUserId = null)
    for (id in listOf("activity-1", "a/b")) {
      val error = runCatching {
        repository.createSuggestionWithVote("trip-1", id, draft, "fake-user")
      }
      assertTrue(error.exceptionOrNull() is ActivityCreationException.NotAuthenticated)
    }
    assertTrue(repository.observeActivities("trip-1").first().isEmpty())
  }

  @Test
  fun suggestionCreationKeepsUnscheduledRetriesIsolatedByTrip() = runBlocking {
    val repository = FakeActivityRepository()
    val unscheduled = draft.copy(startTime = null)
    val first = repository.createSuggestionWithVote("trip-1", "shared-id", unscheduled, "fake-user")
    val second =
        repository.createSuggestionWithVote(
            "trip-2",
            "shared-id",
            unscheduled.copy(name = "Other trip"),
            "fake-user",
        )

    assertEquals(first.vote.uid, second.vote.uid)
    assertEquals(
        first,
        repository.createSuggestionWithVote("trip-1", "shared-id", draft, "fake-user"),
    )
    assertEquals(
        second,
        repository.createSuggestionWithVote("trip-2", "shared-id", draft, "fake-user"),
    )
    assertEquals(listOf(first.activity), repository.observeActivities("trip-1").first())
    assertEquals(listOf(second.activity), repository.observeActivities("trip-2").first())
  }

  @Test
  fun suggestionCreationDoesNotRepairIncompleteStoredPairs() = runBlocking {
    val original =
        FakeActivityRepository().createSuggestionWithVote("trip-1", "id", draft, "fake-user")
    val fixtures =
        listOf(
            listOf(original.activity) to emptyList<Vote>(),
            emptyList<Activity>() to listOf(original.vote),
            listOf(original.activity) to listOf(original.vote.copy(suggestionId = "other")),
        )
    for ((activities, votes) in fixtures) {
      val repository = FakeActivityRepository(activities, votes = votes)
      val failure = runCatching {
        repository.createSuggestionWithVote("trip-1", "id", draft, "fake-user")
      }
          .exceptionOrNull()

      assertTrue(failure is ActivityCreationException.PairConflict)
      assertEquals(activities, repository.observeActivities("trip-1").first())
    }
  }

  @Test
  fun deterministicVoteIdsRejectMalformedUtf16AndMeasureTheLimitInUtf8Bytes() {
    val suggestionId = "__" + "é".repeat(743) + "a"
    val voteId = initialSuggestionVoteId(suggestionId)
    assertEquals("suggestion-$suggestionId", voteId)
    assertEquals(1500, voteId.toByteArray(Charsets.UTF_8).size)
    assertThrows(IllegalArgumentException::class.java) {
      initialSuggestionVoteId(suggestionId + "a")
    }
    assertThrows(IllegalArgumentException::class.java) { initialSuggestionVoteId("bad-\uD800") }
  }

  @Test
  fun suggestionCreationPropagatesCancellation() = runBlocking {
    val cancellation = CancellationException("cancelled")
    val repository = FakeActivityRepository(failure = cancellation)

    val error = runCatching {
      repository.createSuggestionWithVote("trip-1", "id", draft, "fake-user")
    }

    assertSame(cancellation, error.exceptionOrNull())
  }

  @Test
  fun createdActivityIsAcceptedAndAuthoredByTheCurrentUser() = runBlocking {
    val repository = FakeActivityRepository(currentUserId = "user-1")

    val created = repository.createActivity("trip-1", "activity-1", draft)

    assertEquals("activity-1", created.uid)
    assertEquals("trip-1", created.tripId)
    assertEquals(ActivityType.ACCEPTED, created.activityType)
    assertEquals("user-1", created.createdByUserId)
    assertEquals(draft.name, created.name)
    assertEquals(draft.startTime?.epochSecond, created.startTime?.seconds)
  }

  @Test
  fun activityWithoutStartTimeIsRejectedAndNotStored() = runBlocking {
    val repository = FakeActivityRepository()

    val error = runCatching {
      repository.createActivity("trip-1", "activity-1", draft.copy(startTime = null))
    }

    val validation = error.exceptionOrNull() as ActivityCreationException.Validation
    assertEquals(listOf(ActivityDraftError.MissingStartTime), validation.errors)
    assertTrue(repository.observeActivities("trip-1").first().isEmpty())
  }

  @Test
  fun createdActivityIsObservedOnlyInItsTrip() = runBlocking {
    val repository = FakeActivityRepository()

    val created = repository.createActivity("trip-1", "activity-1", draft)

    assertEquals(listOf(created), repository.observeActivities("trip-1").first())
    assertTrue(repository.observeActivities("trip-2").first().isEmpty())
  }

  @Test
  fun retryingWithTheSameIdKeepsOneActivity() = runBlocking {
    val repository = FakeActivityRepository()

    val first = repository.createActivity("trip-1", "activity-1", draft)
    val second = repository.createActivity("trip-1", "activity-1", draft.copy(name = "Changed"))

    assertEquals(first, second)
    assertEquals(
        first,
        repository.createActivity("trip-1", "activity-1", draft.copy(startTime = null)),
    )
    assertEquals(listOf(first), repository.observeActivities("trip-1").first())
  }

  @Test
  fun sameIdByAnotherAuthorIsDenied() {
    val existing = runBlocking {
      FakeActivityRepository(currentUserId = "user-1").createActivity("trip-1", "a", draft)
    }
    val repository = FakeActivityRepository(listOf(existing), currentUserId = "user-2")

    assertThrows(ActivityCreationException.PermissionDenied::class.java) {
      runBlocking { repository.createActivity("trip-1", "a", draft) }
    }
  }

  @Test
  fun sameIdInAnotherTripIsAnotherActivity() = runBlocking {
    val repository = FakeActivityRepository()

    repository.createActivity("trip-1", "a", draft)
    repository.createActivity("trip-2", "a", draft)

    assertEquals(1, repository.observeActivities("trip-1").first().size)
    assertEquals(1, repository.observeActivities("trip-2").first().size)
  }

  @Test
  fun invalidDraftIsRejectedAndNothingIsStored() = runBlocking {
    val repository = FakeActivityRepository()

    val error = runCatching {
      repository.createActivity("trip-1", "a", draft.copy(name = " "))
    }
        .exceptionOrNull()

    assertEquals(
        listOf(ActivityDraftError.BlankName),
        (error as ActivityCreationException.Validation).errors,
    )
    assertTrue(repository.observeActivities("trip-1").first().isEmpty())
  }

  @Test
  fun malformedIdsAreACallerError() {
    val repository = FakeActivityRepository()

    assertThrows(IllegalArgumentException::class.java) {
      runBlocking { repository.createActivity("trip-1", "a/b", draft) }
    }
    assertThrows(IllegalArgumentException::class.java) {
      runBlocking { repository.createActivity(" ", "activity-1", draft) }
    }
  }

  @Test
  fun signedOutUserCannotCreate() {
    val repository = FakeActivityRepository(currentUserId = null)

    assertThrows(ActivityCreationException.NotAuthenticated::class.java) {
      runBlocking { repository.createActivity("trip-1", "a", draft) }
    }
  }

  @Test
  fun configuredFailureIsReportedAsCreationException() {
    val repository = FakeActivityRepository(failure = IOException("offline"))

    assertThrows(ActivityCreationException.Unknown::class.java) {
      runBlocking { repository.createActivity("trip-1", "a", draft) }
    }
    assertThrows(IOException::class.java) {
      runBlocking { repository.observeActivities("trip-1").first() }
    }
  }

  @Test
  fun configuredCreationExceptionIsReportedAsIs() {
    val failure = ActivityCreationException.Network()
    val repository = FakeActivityRepository(failure = failure)

    val error =
        assertThrows(ActivityCreationException.Network::class.java) {
          runBlocking { repository.createActivity("trip-1", "a", draft) }
        }
    assertSame(failure, error)
  }

  @Test
  fun observersOfAnotherTripDoNotSeeInitialActivitiesOfThisOne() = runBlocking {
    val existing = runBlocking { FakeActivityRepository().createActivity("trip-1", "a", draft) }
    val repository = FakeActivityRepository(listOf(existing))

    assertEquals(listOf(existing), repository.observeActivities("trip-1").first())
    assertTrue(repository.observeActivities("trip-2").first().isEmpty())
  }

  @Test
  fun anotherMemberEditsAnActivityAndObserversSeeTheNewDetails() = runBlocking {
    val existing = runBlocking {
      FakeActivityRepository(currentUserId = "author").createActivity("trip-1", "a", draft)
    }
    val repository = FakeActivityRepository(listOf(existing), currentUserId = "editor")
    val changes = draft.copy(name = "Lunch", description = "By the lake", endTime = later)

    val updated = repository.updateActivity("trip-1", "a", changes)

    assertEquals(
        existing.copy(
            name = "Lunch",
            description = "By the lake",
            endTime = later.toFirebaseTimestamp(),
        ),
        updated,
    )
    assertEquals(listOf(updated), repository.observeActivities("trip-1").first())
  }

  @Test
  fun patchesOfDifferentFieldsAreBothKeptAndTheLastPatchOfAFieldWins() = runBlocking {
    val repository = FakeActivityRepository()
    val existing = repository.createActivity("trip-1", "a", draft)

    repository.updateActivity("trip-1", "a", draft.copy(name = "Lunch"), draft)
    repository.updateActivity("trip-1", "a", draft.copy(description = "By the lake"), draft)
    val updated = repository.updateActivity("trip-1", "a", draft.copy(name = "Dinner"), draft)

    assertEquals(existing.copy(name = "Dinner", description = "By the lake"), updated)
    assertEquals(listOf(updated), repository.observeActivities("trip-1").first())
  }

  @Test
  fun editWithoutAnOriginalReplacesEveryDetail() = runBlocking {
    val repository = FakeActivityRepository()
    val existing = repository.createActivity("trip-1", "a", draft)
    repository.updateActivity("trip-1", "a", draft.copy(description = "By the lake"), draft)

    val updated = repository.updateActivity("trip-1", "a", draft.copy(name = "Lunch"))

    assertEquals(existing.copy(name = "Lunch"), updated)
  }

  @Test
  fun anOperationAppliedTwiceChangesNothingEvenAfterALaterEdit() = runBlocking {
    val repository = FakeActivityRepository()
    repository.createActivity("trip-1", "a", draft)
    val edit = draft.copy(name = "Lunch")
    repository.updateActivity("trip-1", "a", edit, draft, "operation-1")
    // Another member renames it after the first answer was lost.
    val later = repository.updateActivity("trip-1", "a", draft.copy(name = "Dinner"), edit)

    val retried = repository.updateActivity("trip-1", "a", edit, draft, "operation-1")

    assertEquals(later, retried)
    assertEquals(listOf(later), repository.observeActivities("trip-1").first())
  }

  @Test
  fun operationIdsAreScopedToTheirTripAndValidatedLikeDocumentIds(): Unit = runBlocking {
    val repository = FakeActivityRepository()
    repository.createActivity("trip-1", "a", draft)
    repository.createActivity("trip-2", "a", draft)
    repository.updateActivity("trip-1", "a", draft.copy(name = "Lunch"), draft, "operation-1")

    val otherTrip =
        repository.updateActivity("trip-2", "a", draft.copy(name = "Lunch"), draft, "operation-1")

    assertEquals("Lunch", otherTrip.name)
    assertThrows(IllegalArgumentException::class.java) {
      runBlocking { repository.updateActivity("trip-1", "a", draft, draft, "a/b") }
    }
  }

  @Test
  fun operationOfARemovedActivityFailsAndIsNotRecorded() = runBlocking {
    val repository = FakeActivityRepository()

    assertThrows(ActivityChangeException.NotFound::class.java) {
      runBlocking { repository.updateActivity("trip-1", "a", draft, draft, "operation-1") }
    }
    assertTrue(repository.observeActivities("trip-1").first().isEmpty())
    // A failed operation is not recorded, so it is applied once the activity exists again.
    repository.createActivity("trip-1", "a", draft)
    val edit = draft.copy(name = "Lunch")
    assertEquals("Lunch", repository.updateActivity("trip-1", "a", edit, draft, "operation-1").name)
  }

  @Test
  fun invalidEditIsRejectedAndTheActivityIsKept() = runBlocking {
    val repository = FakeActivityRepository()
    val existing = repository.createActivity("trip-1", "a", draft)

    val error =
        assertThrows(ActivityChangeException.Validation::class.java) {
          runBlocking { repository.updateActivity("trip-1", "a", draft.copy(startTime = null)) }
        }

    assertEquals(listOf(ActivityDraftError.MissingStartTime), error.errors)
    assertEquals(listOf(existing), repository.observeActivities("trip-1").first())
  }

  @Test
  fun editingAMissingActivityFailsWithoutCreatingIt() = runBlocking {
    val repository = FakeActivityRepository()

    assertThrows(ActivityChangeException.NotFound::class.java) {
      runBlocking { repository.updateActivity("trip-1", "a", draft) }
    }
    assertTrue(repository.observeActivities("trip-1").first().isEmpty())
  }

  @Test
  fun suggestionsCannotBeEditedOrRemovedAsAcceptedActivities() = runBlocking {
    val repository = FakeActivityRepository()
    val (suggestion) = repository.createSuggestionWithVote("trip-1", "s", draft, "fake-user")

    listOf<suspend () -> Unit>(
            { repository.updateActivity("trip-1", "s", draft.copy(name = "Other")) },
            { repository.updateActivity("trip-1", "s", draft.copy(name = "Other"), draft, "op") },
            { repository.deleteActivity("trip-1", "s") },
        )
        .forEach { change ->
          val error =
              assertThrows(ActivityChangeException.NotAccepted::class.java) {
                runBlocking { change() }
              }
          assertEquals(ActivityType.SUGGESTION, error.existing)
        }
    assertEquals(listOf(suggestion), repository.observeActivities("trip-1").first())
  }

  @Test
  fun getAcceptedReturnsOnlyAnAcceptedActivityOfThatTrip() =
      runBlocking<Unit> {
        val repository = FakeActivityRepository()
        val accepted = repository.createActivity("trip-1", "a", draft)
        repository.createSuggestionWithVote("trip-1", "s", draft, "fake-user")

        assertEquals(accepted, repository.getAcceptedActivity("trip-1", "a"))
        assertNull(repository.getAcceptedActivity("trip-1", "s"))
        assertNull(repository.getAcceptedActivity("trip-2", "a"))
        assertThrows(IOException::class.java) {
          runBlocking {
            FakeActivityRepository(failure = IOException("disk")).getAcceptedActivity("trip-1", "a")
          }
        }
      }

  @Test
  fun removingAnActivityTwiceLeavesTheOtherActivities() = runBlocking {
    val repository = FakeActivityRepository()
    repository.createActivity("trip-1", "a", draft)
    val kept = repository.createActivity("trip-1", "b", draft)
    val otherTrip = repository.createActivity("trip-2", "a", draft)

    repository.deleteActivity("trip-1", "a")
    repository.deleteActivity("trip-1", "a")

    assertEquals(listOf(kept), repository.observeActivities("trip-1").first())
    assertEquals(listOf(otherTrip), repository.observeActivities("trip-2").first())
  }

  @Test
  fun changesRequireASignedInUserAndValidIds() {
    val signedOut = FakeActivityRepository(currentUserId = null)
    assertThrows(ActivityChangeException.NotAuthenticated::class.java) {
      runBlocking { signedOut.updateActivity("trip-1", "a", draft) }
    }
    assertThrows(ActivityChangeException.NotAuthenticated::class.java) {
      runBlocking { signedOut.deleteActivity("trip-1", "a") }
    }
    assertThrows(IllegalArgumentException::class.java) {
      runBlocking { FakeActivityRepository().deleteActivity("trip-1", "a/b") }
    }
  }

  @Test
  fun configuredFailureIsReportedAsChangeException() {
    val wrapped = FakeActivityRepository(failure = IOException("disk"))
    assertThrows(ActivityChangeException.Unknown::class.java) {
      runBlocking { wrapped.deleteActivity("trip-1", "a") }
    }
    val failure = ActivityChangeException.Network()
    val error =
        assertThrows(ActivityChangeException.Network::class.java) {
          runBlocking {
            FakeActivityRepository(failure = failure).updateActivity("trip-1", "a", draft)
          }
        }
    assertSame(failure, error)
    assertThrows(CancellationException::class.java) {
      runBlocking {
        FakeActivityRepository(failure = CancellationException("stop"))
            .deleteActivity("trip-1", "a")
      }
    }
  }
}
