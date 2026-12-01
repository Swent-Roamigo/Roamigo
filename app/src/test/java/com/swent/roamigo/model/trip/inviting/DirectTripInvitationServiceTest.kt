// AI assistance was used for implementation support and code review.
package com.swent.roamigo.model.trip.inviting

import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.functions.FirebaseFunctionsException
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

@OptIn(ExperimentalCoroutinesApi::class)
class DirectTripInvitationServiceTest {
  private val dispatcher = StandardTestDispatcher()
  private val user = mock(FirebaseUser::class.java)
  private var currentUser: FirebaseUser? = user

  private val firstId = "a".repeat(64)
  private val secondId = "b".repeat(64)
  private val thirdId = "c".repeat(64)

  private val expiryMillis = 1_900_000_000_000L
  private val expiry = Instant.ofEpochMilli(expiryMillis)

  private val calls = mutableListOf<Pair<String, Map<String, String>>>()

  private var onCall: suspend (String, Map<String, String>) -> Any? = { _, _ ->
    error("Unexpected callable invocation")
  }

  private val service =
      TripInvitationServiceFunctions(
          dispatcher = dispatcher,
          currentUser = { currentUser },
      ) { name, arguments ->
        calls += name to arguments
        onCall(name, arguments)
      }

  private fun reply(vararg responses: Any?) {
    val iterator = responses.iterator()
    onCall = { _, _ -> iterator.next() }
  }

  private fun receipt(
      id: String = firstId,
      requestId: String = "request-1",
      expiration: Any? = expiryMillis,
  ): Map<String, Any?> =
      mapOf(
          "invitationId" to id,
          "requestId" to requestId,
          "expirationTime" to expiration,
      )

  private fun incoming(id: String = firstId): Map<String, Any?> =
      receipt(id) +
          mapOf(
              "tripId" to "trip-1",
              "tripName" to "Lisbon",
              "inviterUserId" to "organizer",
              "inviterName" to "Alex",
          )

  private fun outgoing(id: String = firstId): Map<String, Any?> =
      receipt(id) + mapOf("inviteeUserId" to "friend-1")

  private fun page(
      rows: List<Any?> = emptyList(),
      cursor: Any? = null,
  ): Map<String, Any?> = mapOf("invitations" to rows, "nextCursor" to cursor)

  private suspend fun failureOf(block: suspend () -> Unit): Throwable? =
      try {
        block()
        null
      } catch (error: Exception) {
        error
      }

  @Test
  fun sendUsesTheCorrectCallableAndPreservesInvitationMetadata() =
      runTest(dispatcher) {
        // Firebase may decode a numeric timestamp as a Long or a Double.
        for (timestamp in listOf(expiryMillis, expiryMillis.toDouble())) {
          calls.clear()
          reply(receipt(expiration = timestamp))

          val result = service.sendDirectInvitation("trip-1", "friend-1")

          assertEquals(
              OutgoingTripInvitation(
                  DirectInvitationKey(firstId, "request-1"),
                  "trip-1",
                  "friend-1",
                  expiry,
              ),
              result,
          )
          assertEquals(
              listOf(
                  "sendDirectTripInvitation" to
                      mapOf("tripId" to "trip-1", "inviteeUserId" to "friend-1")
              ),
              calls,
          )
        }
      }

  @Test
  fun incomingPaginationContinuesAfterAnEmptyPage() =
      runTest(dispatcher) {
        reply(
            page(cursor = firstId),
            page(listOf(incoming(secondId)), secondId),
            page(listOf(incoming(thirdId) + mapOf("tripId" to "trip-2", "tripName" to "Rome"))),
        )

        val result = service.listIncomingInvitations()

        assertEquals(
            listOf(
                IncomingTripInvitation(
                    DirectInvitationKey(secondId, "request-1"),
                    "trip-1",
                    "Lisbon",
                    "organizer",
                    "Alex",
                    expiry,
                ),
                IncomingTripInvitation(
                    DirectInvitationKey(thirdId, "request-1"),
                    "trip-2",
                    "Rome",
                    "organizer",
                    "Alex",
                    expiry,
                ),
            ),
            result,
        )

        assertEquals(
            listOf(
                "listIncomingDirectTripInvitations" to emptyMap<String, String>(),
                "listIncomingDirectTripInvitations" to mapOf("cursor" to firstId),
                "listIncomingDirectTripInvitations" to mapOf("cursor" to secondId),
            ),
            calls,
        )
      }

  @Test
  fun outgoingPaginationPreservesTheTripIdAcrossEmptyPages() =
      runTest(dispatcher) {
        reply(
            page(listOf(outgoing(firstId)), firstId),
            page(cursor = secondId),
            page(listOf(outgoing(thirdId) + ("inviteeUserId" to "friend-2"))),
        )

        val result = service.listSentInvitations("trip-1")

        assertEquals(
            listOf(
                OutgoingTripInvitation(
                    DirectInvitationKey(firstId, "request-1"),
                    "trip-1",
                    "friend-1",
                    expiry,
                ),
                OutgoingTripInvitation(
                    DirectInvitationKey(thirdId, "request-1"),
                    "trip-1",
                    "friend-2",
                    expiry,
                ),
            ),
            result,
        )

        assertEquals(
            listOf(
                "listSentDirectTripInvitations" to mapOf("tripId" to "trip-1"),
                "listSentDirectTripInvitations" to mapOf("tripId" to "trip-1", "cursor" to firstId),
                "listSentDirectTripInvitations" to
                    mapOf("tripId" to "trip-1", "cursor" to secondId),
            ),
            calls,
        )
      }

  @Test
  fun emptyFinalPagesReturnEmptyLists() =
      runTest(dispatcher) {
        reply(page(), page())

        assertTrue(service.listIncomingInvitations().isEmpty())
        assertTrue(service.listSentInvitations("trip-1").isEmpty())

        assertEquals(2, calls.size)
      }

  @Test
  fun missingBlankOrMalformedInviterNamesBecomeNull() =
      runTest(dispatcher) {
        val rows =
            listOf(
                incoming() - "inviterName",
                incoming() + ("inviterName" to null),
                incoming() + ("inviterName" to "  "),
                incoming() + ("inviterName" to 42),
            )

        for (row in rows) {
          reply(page(listOf(row)))

          assertNull(service.listIncomingInvitations().single().inviterName)
        }
      }

  @Test
  fun responsesUseTheExactInvitationGeneration() =
      runTest(dispatcher) {
        val first = DirectInvitationKey(firstId, "request-1")
        val replacement = DirectInvitationKey(firstId, "request-2")

        reply(
            mapOf("tripId" to "trip-1"),
            mapOf("tripId" to "trip-1"),
            mapOf("tripId" to "trip-1"),
        )

        assertEquals("trip-1", service.acceptDirectInvitation(first))
        service.declineDirectInvitation(replacement)
        service.revokeDirectInvitation(replacement)

        assertEquals(
            listOf(
                "acceptDirectTripInvitation" to
                    mapOf("invitationId" to firstId, "requestId" to "request-1"),
                "declineDirectTripInvitation" to
                    mapOf("invitationId" to firstId, "requestId" to "request-2"),
                "revokeDirectTripInvitation" to
                    mapOf("invitationId" to firstId, "requestId" to "request-2"),
            ),
            calls,
        )
      }

  @Test
  fun malformedInvitationIdentifiersAreRejected() =
      runTest(dispatcher) {
        val valid = receipt()

        val malformed =
            listOf(
                valid - "invitationId",
                valid - "requestId",
                valid + ("invitationId" to "not-a-hash"),
                valid + ("invitationId" to "a".repeat(63)),
                valid + ("requestId" to ""),
                valid + ("requestId" to "bad/id"),
                valid + ("requestId" to 42),
            )

        for (response in malformed) {
          reply(response)

          assertTrue(
              failureOf { service.sendDirectInvitation("trip-1", "friend-1") }
                  is InvitationException.Unavailable
          )
        }
      }

  @Test
  fun missingOrMalformedExpirationIsRejected() =
      runTest(dispatcher) {
        val invalidTimestamps =
            listOf(
                null,
                "soon",
                Double.NaN,
                Double.POSITIVE_INFINITY,
                1.25,
                -1L,
                0L,
                253_402_300_800_000L,
            )

        for (timestamp in invalidTimestamps) {
          reply(receipt(expiration = timestamp))

          assertTrue(
              failureOf { service.sendDirectInvitation("trip-1", "friend-1") }
                  is InvitationException.Unavailable
          )
        }

        reply(receipt() - "expirationTime")

        assertTrue(
            failureOf { service.sendDirectInvitation("trip-1", "friend-1") }
                is InvitationException.Unavailable
        )
      }

  @Test
  fun malformedPagesAreNotTreatedAsEmptyResults() =
      runTest(dispatcher) {
        val malformed =
            listOf(
                null,
                "not-a-map",
                page() - "nextCursor",
                page() - "invitations",
                page() + ("invitations" to "not-a-list"),
                page(listOf("not-a-map")),
                page(cursor = "invalid-cursor"),
                page(cursor = 42),
            )

        for (response in malformed) {
          reply(response)

          assertTrue(
              failureOf { service.listIncomingInvitations() } is InvitationException.Unavailable
          )

          reply(response)

          assertTrue(
              failureOf { service.listSentInvitations("trip-1") } is InvitationException.Unavailable
          )
        }
      }

  @Test
  fun missingRequiredInvitationFieldsAreRejected() =
      runTest(dispatcher) {
        for (field in listOf("tripId", "tripName", "inviterUserId")) {
          reply(page(listOf(incoming() - field)))

          assertTrue(
              failureOf { service.listIncomingInvitations() } is InvitationException.Unavailable
          )
        }

        reply(page(listOf(outgoing() - "inviteeUserId")))

        assertTrue(
            failureOf { service.listSentInvitations("trip-1") } is InvitationException.Unavailable
        )
      }

  @Test
  fun repeatedOrBackwardCursorsCannotCauseAnInfiniteLoop() =
      runTest(dispatcher) {
        for (invalidCursor in listOf(firstId, secondId)) {
          calls.clear()

          reply(
              page(cursor = secondId),
              page(cursor = invalidCursor),
          )

          assertTrue(
              failureOf { service.listIncomingInvitations() } is InvitationException.Unavailable
          )

          assertEquals(2, calls.size)
        }
      }

  @Test
  fun malformedResponseActionsAreNotReportedAsSuccessful() =
      runTest(dispatcher) {
        val key = DirectInvitationKey(firstId, "request-1")

        reply(emptyMap<String, Any?>())

        assertTrue(
            failureOf { service.acceptDirectInvitation(key) } is InvitationException.Unavailable
        )

        reply(mapOf("tripId" to " "))

        assertTrue(
            failureOf { service.declineDirectInvitation(key) } is InvitationException.Unavailable
        )

        reply(mapOf("tripId" to 42))

        assertTrue(
            failureOf { service.revokeDirectInvitation(key) } is InvitationException.Unavailable
        )
      }

  @Test
  fun signedOutUsersCannotStartDirectInvitationOperations() =
      runTest(dispatcher) {
        currentUser = null

        assertTrue(
            failureOf { service.listIncomingInvitations() } is InvitationException.NotAllowed
        )

        assertTrue(
            failureOf { service.sendDirectInvitation("trip-1", "friend-1") }
                is InvitationException.NotAllowed
        )

        assertTrue(calls.isEmpty())
      }

  @Test
  fun accountChangesDiscardResultsAndStopPagination() =
      runTest(dispatcher) {
        onCall = { _, arguments ->
          if ("cursor" !in arguments) {
            page(listOf(incoming(firstId)), firstId)
          } else {
            currentUser = mock(FirebaseUser::class.java)
            page(listOf(incoming(secondId)), secondId)
          }
        }

        assertTrue(
            failureOf { service.listIncomingInvitations() } is InvitationException.NotAllowed
        )

        assertEquals(2, calls.size)
      }

  @Test
  fun failureOnALaterPageDoesNotReturnPartialResults() =
      runTest(dispatcher) {
        onCall = { _, arguments ->
          if ("cursor" !in arguments) {
            page(listOf(incoming()), firstId)
          } else {
            throw InvitationException.Unavailable()
          }
        }

        assertTrue(
            failureOf { service.listIncomingInvitations() } is InvitationException.Unavailable
        )

        assertEquals(2, calls.size)
      }

  @Test
  fun domainFailuresReachTheCallerWithoutBeingReplaced() =
      runTest(dispatcher) {
        onCall = { _, _ -> throw InvitationException.Full() }

        assertTrue(
            failureOf { service.sendDirectInvitation("trip-1", "friend-1") }
                is InvitationException.Full
        )

        onCall = { _, _ -> throw InvitationException.Conflict() }

        assertTrue(
            failureOf { service.sendDirectInvitation("trip-1", "friend-1") }
                is InvitationException.Conflict
        )
      }

  @Test
  fun cancelledRequestWhileCallerIsActiveBecomesUnavailable() =
      runTest(dispatcher) {
        val error = CancellationException("Firebase task cancelled")

        onCall = { _, _ -> throw error }

        val failure = failureOf { service.listIncomingInvitations() }

        assertTrue(failure is InvitationException.Unavailable)

        assertSame(
            error,
            generateSequence(failure) { it.cause }.last(),
        )
      }

  @Test
  fun cancellingAnInFlightOperationPreventsFurtherPageRequests() =
      runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        var observedFailure: Exception? = null

        onCall = { _, _ ->
          gate.await()
          page(cursor = firstId)
        }

        val job = launch {
          try {
            service.listIncomingInvitations()
          } catch (error: Exception) {
            observedFailure = error
            throw error
          }
        }

        runCurrent()

        assertEquals(1, calls.size)

        job.cancelAndJoin()

        assertTrue(job.isCancelled)
        assertTrue(observedFailure is CancellationException)
        assertEquals(1, calls.size)
      }

  @Test
  fun fakeSupportsSendingRevokingAndReplacingInvitations() = runTest {
    val fake = FakeTripInvitationService()

    val first = fake.sendDirectInvitation("trip-1", "friend-1")

    assertEquals(first, fake.sendDirectInvitation("trip-1", "friend-1"))
    assertEquals(listOf(first), fake.listSentInvitations("trip-1"))
    assertTrue(fake.listSentInvitations("other-trip").isEmpty())

    fake.failure = InvitationException.Unavailable()

    assertTrue(
        failureOf { fake.revokeDirectInvitation(first.key) } is InvitationException.Unavailable
    )

    fake.failure = null

    assertEquals(listOf(first), fake.listSentInvitations("trip-1"))

    fake.revokeDirectInvitation(first.key)

    assertTrue(fake.listSentInvitations("trip-1").isEmpty())

    val replacement = fake.sendDirectInvitation("trip-1", "friend-1")

    assertEquals(first.key.invitationId, replacement.key.invitationId)
    assertNotEquals(first.key.requestId, replacement.key.requestId)

    assertTrue(failureOf { fake.revokeDirectInvitation(first.key) } is InvitationException.Invalid)

    assertEquals(listOf(replacement), fake.listSentInvitations("trip-1"))
  }

  @Test
  fun fakeUpdatesIncomingInvitationsOnlyAfterSuccessfulResponses() = runTest {
    val fake = FakeTripInvitationService()

    val first =
        IncomingTripInvitation(
            DirectInvitationKey(firstId, "request-1"),
            "trip-1",
            "Lisbon",
            "organizer",
            "Alex",
            expiry,
        )

    val second =
        first.copy(
            key = DirectInvitationKey(secondId, "request-2"),
            tripId = "trip-2",
        )

    fake.incomingInvitations += listOf(first, second)

    fake.failure = InvitationException.Unavailable()

    assertTrue(
        failureOf { fake.acceptDirectInvitation(first.key) } is InvitationException.Unavailable
    )

    fake.failure = null

    assertEquals(listOf(first, second), fake.listIncomingInvitations())

    assertEquals("trip-1", fake.acceptDirectInvitation(first.key))
    assertEquals(listOf(second), fake.listIncomingInvitations())

    fake.declineDirectInvitation(second.key)

    assertTrue(fake.listIncomingInvitations().isEmpty())
  }

  @Test
  fun unexpectedFirebaseNetworkFailuresBecomeUnavailable() =
      runTest(dispatcher) {
        val error = FirebaseNetworkException("Network unavailable")

        onCall = { _, _ -> throw error }

        val failure = failureOf { service.listIncomingInvitations() }

        assertTrue(failure is InvitationException.Unavailable)
        assertSame(error, generateSequence(failure) { it.cause }.last())
      }

  @Test
  fun backendAuthenticationFailureBecomesNotAllowed() =
      runTest(dispatcher) {
        val error = mock(FirebaseFunctionsException::class.java)

        `when`(error.code).thenReturn(FirebaseFunctionsException.Code.UNAUTHENTICATED)

        onCall = { _, _ -> throw invitationExceptionFor(error.code, error) }

        val failure = failureOf { service.listIncomingInvitations() }

        assertTrue(failure is InvitationException.NotAllowed)
        assertSame(error, generateSequence(failure) { it.cause }.last())
      }
}
