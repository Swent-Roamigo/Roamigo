// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip.inviting

import java.time.Instant

/** A preview of an invitation to a trip, for tests; override only what the test is about. */
fun samplePreview(
    tripId: String = "trip-1",
    tripName: String = "Lisbon with friends",
    inviterName: String? = "Alex",
    alreadyMember: Boolean = false,
) = InvitationPreview(tripId, tripName, inviterName, alreadyMember)

/**
 * In-memory invitations for tests: records calls, simulates successful state
 * changes and fails on demand.
 *
 * Does not reproduce backend authorization, expiration, transaction semantics
 * or idempotent terminal response retries. Those are covered by Firebase
 * emulator tests.
 */
class FakeTripInvitationService(
    var link: InvitationLink = InvitationLink("fake-invitation-token"),
    var preview: InvitationPreview = samplePreview(tripId = "trip", tripName = "Lisbon"),
    var failure: Exception? = null,
) : TripInvitationService {
  val createdFor = mutableListOf<String>()
  val previewed = mutableListOf<String>()
  val accepted = mutableListOf<String>()
  val revokedFor = mutableListOf<String>()
  val removedMembers = mutableListOf<Pair<String, String>>()
  val incomingInvitations = mutableListOf<IncomingTripInvitation>()
  val sentInvitations = mutableListOf<OutgoingTripInvitation>()

  val directSentFor = mutableListOf<Pair<String, String>>()
  val directAccepted = mutableListOf<DirectInvitationKey>()
  val directDeclined = mutableListOf<DirectInvitationKey>()
  val directRevoked = mutableListOf<DirectInvitationKey>()
  val sentInvitationsRequestedFor = mutableListOf<String>()

  var incomingInvitationsRequested = 0

  var directExpiresAt: Instant = Instant.parse("2100-01-01T00:00:00Z")

  private var generation = 0

  /** Suspends every call until it is completed, to observe the state while a call is running. */
  var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

  /** When set, each call returns the next link, so a new link can be told from the old one. */
  var links: Iterator<InvitationLink>? = null

  override suspend fun createLink(tripId: String): InvitationLink {
    createdFor += tripId
    enter()
    return links?.takeIf { it.hasNext() }?.next() ?: link
  }

  override suspend fun preview(token: String): InvitationPreview {
    previewed += token
    enter()
    return preview
  }

  override suspend fun accept(token: String): String {
    accepted += token
    enter()
    return preview.tripId
  }

  override suspend fun revokeLinks(tripId: String) {
    revokedFor += tripId
    enter()
  }

  override suspend fun removeMember(tripId: String, memberId: String) {
    removedMembers += tripId to memberId
    enter()
  }

  private suspend fun enter() {
    gate?.await()
    failure?.let { throw it }
  }

  override suspend fun sendDirectInvitation(
    tripId: String,
    inviteeUserId: String,
  ): OutgoingTripInvitation {
    directSentFor += tripId to inviteeUserId
    enter()

    val existing =
      sentInvitations.firstOrNull {
        it.tripId == tripId && it.inviteeUserId == inviteeUserId
      }

    if (existing != null) return existing

    val invitation =
      OutgoingTripInvitation(
        key =
          DirectInvitationKey(
            invitationId = "fake:${tripId.length}:$tripId:$inviteeUserId",
            requestId = "request-${++generation}",
          ),
        tripId = tripId,
        inviteeUserId = inviteeUserId,
        expiresAt = directExpiresAt,
      )

    sentInvitations += invitation
    return invitation
  }

  override suspend fun listIncomingInvitations(): List<IncomingTripInvitation> {
    incomingInvitationsRequested++
    enter()
    return incomingInvitations.toList()
  }

  override suspend fun listSentInvitations(tripId: String): List<OutgoingTripInvitation> {
    sentInvitationsRequestedFor += tripId
    enter()
    return sentInvitations.filter { it.tripId == tripId }
  }

  override suspend fun acceptDirectInvitation(key: DirectInvitationKey): String {
    directAccepted += key
    enter()

    val invitation =
      incomingInvitations.firstOrNull { it.key == key }
        ?: throw InvitationException.Invalid()

    incomingInvitations.remove(invitation)
    return invitation.tripId
  }

  override suspend fun declineDirectInvitation(key: DirectInvitationKey) {
    directDeclined += key
    enter()

    if (!incomingInvitations.removeAll { it.key == key }) {
      throw InvitationException.Invalid()
    }
  }

  override suspend fun revokeDirectInvitation(key: DirectInvitationKey) {
    directRevoked += key
    enter()

    if (!sentInvitations.removeAll { it.key == key }) {
      throw InvitationException.Invalid()
    }
  }
}
