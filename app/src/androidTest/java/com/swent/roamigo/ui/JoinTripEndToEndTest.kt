// AI assistance was used for implementation support.
package com.swent.roamigo.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import com.swent.roamigo.EmulatorMember
import com.swent.roamigo.R
import com.swent.roamigo.emulatorCall
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.authentication.AuthRepositoryFirebase
import com.swent.roamigo.model.destination.FakeDestinationRepository
import com.swent.roamigo.model.friends.FakeFriendRepository
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.TripDraft
import com.swent.roamigo.model.trip.inviting.InvitationLinks
import com.swent.roamigo.model.trip.voting.VoteRepositoryFirestore
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.waitFor
import com.swent.roamigo.waitUntilGone
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A friend invites someone to a trip and the invited person joins it from the app. Only the person
 * who joins is driven through the UI; the organiser is a second account on the same emulators.
 * Joining changes who is on the trip, which clients cannot write, so the real Cloud Functions, the
 * Firestore rules and the Auth emulator all take part.
 *
 * Requires the Auth, Firestore and Functions emulators for demo-roamigo.
 */
@RunWith(AndroidJUnit4::class)
class JoinTripEndToEndTest {
  @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()
  private lateinit var organiser: EmulatorMember
  private lateinit var joiner: EmulatorMember
  private val tripId = "join-e2e-${UUID.randomUUID()}"
  private val tripName = "Lisbon with friends"

  @Before
  fun setUp(): Unit = runBlocking {
    withTimeout(60_000.milliseconds) {
      organiser = EmulatorMember.signIn(composeRule.activity, "organiser", "Maya")
      joiner = EmulatorMember.signIn(composeRule.activity, "joiner", "Alex")
      val start = Instant.now().plus(1, ChronoUnit.DAYS)
      organiser.trips.createTrip(
          tripId,
          TripDraft(
              name = tripName,
              destinations = listOf(TripLocation(38.7223, -9.1393, "Lisbon", "PT")),
              startDate = start,
              endDate = start.plus(3, ChronoUnit.DAYS),
              flexibleDates = false,
              travelMode = TravelMode.GROUP,
              travelerCount = 3,
          ),
      )
    }
  }

  @After
  fun tearDown() {
    if (::joiner.isInitialized) joiner.close()
    if (::organiser.isInitialized) organiser.close()
  }

  @Test
  fun pastingTheInvitationLinkJoinsTheTripAndTripsHomeShowsIt() {
    val link = emulatorCall {
      InvitationLinks.linkFor(organiser.invitations.createLink(tripId).token)
    }
    launchAppAsJoiner()
    openJoinDialog()
    // The link arrives inside the message the organiser shared, not on a line of its own.
    composeRule
        .onNodeWithTag(C.Tag.join_code_field)
        .performTextInput("Join my trip to Lisbon! $link See you there")
    composeRule.onNodeWithTag(C.Tag.join_code_submit).performClick()

    // The invited person sees who invited them and to what, before being on the trip.
    composeRule.waitFor(hasTestTag(C.Tag.join_screen))
    composeRule.waitFor(hasText(string(R.string.join_invited_by, organiser.displayName)))
    composeRule.waitFor(hasText(tripName))
    assertEquals(listOf(organiser.uid), membersAsOrganiser())

    composeRule.onNodeWithTag(C.Tag.join_button).performClick()

    // The join screen gives way to the trip, and the server now lists both members.
    composeRule.waitUntilGone(hasTestTag(C.Tag.join_screen))
    composeRule.waitFor(hasText(tripName))
    assertEquals(setOf(organiser.uid, joiner.uid), membersAsOrganiser().toSet())
    assertEquals(tripId, emulatorCall { joiner.trips.getCurrentTrip(tripId)?.uid })

    // Going back reaches Trips home, which loads the trip it did not know before.
    composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
    composeRule.waitFor(hasTestTag(C.Tag.trips_main_trip_card))

    // Using the same link again changes nothing: nobody is added twice.
    val again = emulatorCall { joiner.invitations.accept(linkToken(link)) }
    assertEquals(tripId, again)
    assertEquals(setOf(organiser.uid, joiner.uid), membersAsOrganiser().toSet())
    assertEquals(2, membersAsOrganiser().size)
  }

  @Test
  fun aRevokedInvitationIsRefusedAndNobodyJoins() {
    val token = emulatorCall {
      organiser.invitations.createLink(tripId).token.also {
        // The organiser changes their mind after sharing the link.
        organiser.invitations.revokeLinks(tripId)
      }
    }
    launchAppAsJoiner()
    openJoinDialog()
    composeRule.onNodeWithTag(C.Tag.join_code_field).performTextInput(token)
    composeRule.onNodeWithTag(C.Tag.join_code_submit).performClick()

    composeRule.waitFor(hasText(string(R.string.join_invalid)))
    composeRule.onAllNodes(hasTestTag(C.Tag.join_button)).assertCountEquals(0)
    assertEquals(listOf(organiser.uid), membersAsOrganiser())
    // The trip stays closed to them: the rules refuse the read, the screen does not just hide it.
    val refusal = runCatching { emulatorCall { joiner.trips.getTrip(tripId) } }.exceptionOrNull()
    assertEquals(
        FirebaseFirestoreException.Code.PERMISSION_DENIED,
        generateSequence(refusal) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
            ?.code,
    )
    // The explicit server read reports the same: a trip the rules refuse is not found.
    assertEquals(null, emulatorCall { joiner.trips.getCurrentTrip(tripId) })
  }

  private fun launchAppAsJoiner() {
    composeRule.setContent {
      RoamigoTheme {
        TestRoamigoApp(
            friendRepository = FakeFriendRepository(joiner.uid),
            voteRepository = VoteRepositoryFirestore(joiner.db),
            destinationRepository = FakeDestinationRepository(),
            tripRepository = joiner.trips,
            authRepository = AuthRepositoryFirebase(joiner.auth),
            invitationService = joiner.invitations,
        )
      }
    }
  }

  private fun openJoinDialog() {
    composeRule.waitFor(hasTestTag(C.Tag.trips_join_button))
    composeRule.onNodeWithTag(C.Tag.trips_join_button).performScrollTo().performClick()
    composeRule.waitFor(hasTestTag(C.Tag.join_code_dialog))
  }

  /**
   * The members of the trip as the server holds them, read by the organiser from the server (not
   * from the cache or a pending write). The trip's member list and the member documents are two
   * representations of membership, so both are read and must agree.
   */
  private fun membersAsOrganiser(): List<String> = emulatorCall {
    val onTrip = requireNotNull(organiser.trips.getCurrentTrip(tripId)).memberIds
    val documents =
        organiser.db
            .collection("trips")
            .document(tripId)
            .collection("members")
            .get(Source.SERVER)
            .await()
            .documents
            .map { requireNotNull(it.getString("userId")) }
    assertEquals(onTrip.toSet(), documents.toSet())
    assertEquals("a member is listed twice", documents.size, documents.toSet().size)
    onTrip
  }

  private fun linkToken(link: String): String = requireNotNull(InvitationLinks.tokenFrom(link))

  private fun string(resourceId: Int, vararg args: Any) =
      composeRule.activity.getString(resourceId, *args)
}
