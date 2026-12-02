// AI assistance was used for implementation support and code review.
package com.swent.roamigo.model.trip.inviting

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.swent.roamigo.FirebaseEmulators
import com.swent.roamigo.model.FUNCTIONS_REGION
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.friends.FriendRepositoryFirestore
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.TripDraft
import com.swent.roamigo.model.trip.TripMemberRole
import com.swent.roamigo.model.trip.TripRepositoryFirestore
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Exercises the real Android invitation service against the Auth, Firestore and Functions
 * emulators, without mocked callable responses.
 */
@RunWith(AndroidJUnit4::class)
class DirectTripInvitationServiceEmulatorTest {

  private val apps = mutableListOf<FirebaseApp>()

  private val tripId = "direct-invitation-${UUID.randomUUID()}"

  private lateinit var owner: Client
  private lateinit var recipient: Client

  private val draft =
      TripDraft(
          name = "Lisbon with friends",
          destinations = listOf(TripLocation(38.7223, -9.1393, "Lisbon")),
          startDate = Instant.ofEpochSecond(1_900_000_000),
          endDate = Instant.ofEpochSecond(1_900_300_000),
          flexibleDates = false,
          travelMode = TravelMode.SOLO,
          travelerCount = 1,
      )

  @Before
  fun setUp() = emulatorTest {
    owner = newClient()
    recipient = newClient()

    val request = owner.friends.sendFriendRequest(recipient.id)

    recipient.friends.acceptFriendRequest(owner.id, request.uid)

    owner.trips.createTrip(tripId, draft)
  }

  @After
  fun tearDown() {
    apps.forEach { it.delete() }
    apps.clear()
  }

  @Test
  fun directInvitationCanBeSentListedAndAccepted() = emulatorTest {
    val sent =
        owner.invitations.sendDirectInvitation(
            tripId,
            recipient.id,
        )

    assertEquals(tripId, sent.tripId)
    assertEquals(recipient.id, sent.inviteeUserId)

    assertEquals(
        listOf(sent),
        owner.invitations.listSentInvitations(tripId),
    )

    val incoming = recipient.invitations.listIncomingInvitations().single()

    assertEquals(sent.key, incoming.key)
    assertEquals(sent.expiresAt, incoming.expiresAt)
    assertEquals(tripId, incoming.tripId)
    assertEquals(draft.name, incoming.tripName)
    assertEquals(owner.id, incoming.inviterUserId)

    assertEquals(
        tripId,
        recipient.invitations.acceptDirectInvitation(incoming.key),
    )

    assertTrue(recipient.invitations.listIncomingInvitations().isEmpty())

    assertTrue(owner.invitations.listSentInvitations(tripId).isEmpty())

    val joined =
        recipient.trips.getTrip(tripId) ?: error("Accepted trip is not readable by its new member")

    assertEquals(
        setOf(owner.id, recipient.id),
        joined.memberIds.toSet(),
    )

    assertEquals(TravelMode.GROUP, joined.travelMode)
    assertEquals(2, joined.travelerCount)

    val members = owner.trips.getMembersForTrip(tripId)

    assertEquals(2, members.size)

    assertEquals(
        TripMemberRole.EDITOR,
        members.single { it.userId == recipient.id }.role,
    )
  }

  @Test
  fun directInvitationCanBeDeclinedReplacedAndRevoked() = emulatorTest {
    val first = owner.invitations.sendDirectInvitation(tripId, recipient.id)

    val incoming = recipient.invitations.listIncomingInvitations().single()

    assertEquals(first.key, incoming.key)

    recipient.invitations.declineDirectInvitation(incoming.key)

    assertTrue(recipient.invitations.listIncomingInvitations().isEmpty())

    assertTrue(owner.invitations.listSentInvitations(tripId).isEmpty())

    val replacement = owner.invitations.sendDirectInvitation(tripId, recipient.id)

    assertEquals(
        first.key.invitationId,
        replacement.key.invitationId,
    )

    assertNotEquals(
        first.key.requestId,
        replacement.key.requestId,
    )

    assertEquals(
        replacement.key,
        recipient.invitations.listIncomingInvitations().single().key,
    )

    owner.invitations.revokeDirectInvitation(replacement.key)

    assertTrue(recipient.invitations.listIncomingInvitations().isEmpty())

    assertTrue(owner.invitations.listSentInvitations(tripId).isEmpty())

    assertTrue(recipient.trips.getTrips().none { it.uid == tripId })

    assertEquals(
        listOf(owner.id),
        owner.trips.getMembersForTrip(tripId).map { it.userId },
    )
  }

  private suspend fun newClient(): Client {
    val context = InstrumentationRegistry.getInstrumentation().targetContext

    val app =
        FirebaseEmulators.newApp(
            context,
            "direct-invitations-${UUID.randomUUID()}",
        )

    apps += app

    val auth = FirebaseEmulators.auth(app)
    val db = FirebaseEmulators.firestore(app)

    val user = requireNotNull(auth.signInAnonymously().await().user)

    return Client(
        id = user.uid,
        friends = FriendRepositoryFirestore(db, auth),
        trips = TripRepositoryFirestore(db) { auth.currentUser?.uid },
        invitations =
            TripInvitationServiceFunctions(
                currentUser = { auth.currentUser },
                invoker = EmulatorCallableInvoker(auth),
            ),
    )
  }

  private data class Client(
      val id: String,
      val friends: FriendRepositoryFirestore,
      val trips: TripRepositoryFirestore,
      val invitations: TripInvitationService,
  )

  /**
   * Calls the real Functions emulator using the callable HTTP protocol. Avoids the Firebase
   * Functions SDK's Instance ID initialization, which requires production-style Firebase
   * configuration.
   */
  private class EmulatorCallableInvoker(
      private val auth: FirebaseAuth,
  ) : CallableInvoker {

    override suspend fun call(
        name: String,
        arguments: Map<String, String>,
    ): Any? =
        withContext(Dispatchers.IO) {
          val user = requireNotNull(auth.currentUser)
          val token = requireNotNull(user.getIdToken(true).await().token)

          val endpoint =
              "http://${FirebaseEmulators.HOST}:${FirebaseEmulators.FUNCTIONS_PORT}" +
                  "/${FirebaseEmulators.PROJECT_ID}/$FUNCTIONS_REGION/$name"

          val connection = URL(endpoint).openConnection() as HttpURLConnection

          try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.doOutput = true
            connection.setRequestProperty(
                "Content-Type",
                "application/json",
            )
            connection.setRequestProperty(
                "Authorization",
                "Bearer $token",
            )

            val payload = JSONObject().put("data", JSONObject(arguments))

            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            val status = connection.responseCode
            val response =
                (if (status in 200..299) connection.inputStream else connection.errorStream)
                    ?.bufferedReader()
                    ?.use { it.readText() }
                    .orEmpty()

            assertEquals(
                "$name failed: $response",
                HttpURLConnection.HTTP_OK,
                status,
            )

            val envelope = JSONObject(response)

            assertTrue(
                "$name returned an invalid callable response",
                envelope.has("result") && !envelope.has("error"),
            )

            decodeJson(envelope.get("result"))
          } finally {
            connection.disconnect()
          }
        }

    private fun decodeJson(value: Any?): Any? =
        when (value) {
          null,
          JSONObject.NULL -> null

          is JSONObject ->
              value.keys().asSequence().associateWith { key -> decodeJson(value.get(key)) }

          is JSONArray -> List(value.length()) { index -> decodeJson(value.get(index)) }

          else -> value
        }
  }

  private fun emulatorTest(block: suspend () -> Unit): Unit = runBlocking {
    withTimeout(60_000) { block() }
  }
}
