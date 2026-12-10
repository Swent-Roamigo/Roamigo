// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui

import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.auth.UserProfileChangeRequest
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Source
import com.swent.roamigo.EmulatorMember
import com.swent.roamigo.R
import com.swent.roamigo.emulatorCall
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.authentication.AuthRepositoryFirebase
import com.swent.roamigo.model.destination.FakeDestinationRepository
import com.swent.roamigo.model.place.FakePlaceRepository
import com.swent.roamigo.model.place.Place
import com.swent.roamigo.model.place.PlaceCandidate
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.TripDraft
import com.swent.roamigo.model.trip.activity.ActivityRepositoryFirestore
import com.swent.roamigo.model.trip.activity.initialSuggestionVoteId
import com.swent.roamigo.model.trip.voting.VoteRepositoryFirestore
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.components.bestPatternFormatter
import com.swent.roamigo.ui.navigation.Route
import com.swent.roamigo.ui.navigation.tripIdOrNull
import com.swent.roamigo.ui.placepicker.PlacePickerTestTags
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.ui.trip.activity.ActivityFormTestTags
import com.swent.roamigo.waitFor
import com.swent.roamigo.waitUntilGone
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.tasks.await
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Drives the production NavHost with two independent Auth and Firestore emulator sessions. */
@RunWith(AndroidJUnit4::class)
class SuggestionEndToEndTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private lateinit var creator: EmulatorMember
  private lateinit var teammate: EmulatorMember
  private lateinit var nav: NavHostController
  private val session = mutableStateOf<EmulatorMember?>(null)
  private val tripId = "suggestion-e2e-${UUID.randomUUID()}"
  private val tripName = "Lisbon market weekend"
  private val suggestionName = "Explore the market"
  private val description = "Try the food stalls together"
  private val place = Place("Time Out Market", "Lisbon", 38.707, -9.146, "PT")
  private val candidate = PlaceCandidate("market", place.name, place.address)
  private val zone = ZoneId.systemDefault()
  private val tripDay = LocalDate.now(zone)
  private val scheduledStart = tripDay.atTime(12, 0).atZone(zone)

  @Before
  fun setUp() {
    creator = emulatorCall { EmulatorMember.signIn(compose.activity, "creator", "Maya") }
    teammate = emulatorCall { EmulatorMember.signIn(compose.activity, "teammate", "Alex") }
    emulatorCall {
      for (member in listOf(creator, teammate)) {
        requireNotNull(member.auth.currentUser)
            .updateProfile(
                UserProfileChangeRequest.Builder().setDisplayName(member.displayName).build()
            )
            .await()
      }
      creator.trips.createTrip(
          tripId,
          TripDraft(
              name = tripName,
              destinations = listOf(TripLocation(38.7223, -9.1393, "Lisbon", "PT")),
              startDate = tripDay.atStartOfDay(zone).toInstant(),
              endDate = tripDay.plusDays(2).atStartOfDay(zone).toInstant(),
              flexibleDates = false,
              travelMode = TravelMode.GROUP,
              travelerCount = 2,
          ),
      )
      teammate.invitations.accept(creator.invitations.createLink(tripId).token)
    }
  }

  @After
  fun tearDown() {
    try {
      compose.runOnIdle { session.value = null }
      compose.waitForIdle()
    } finally {
      try {
        if (::teammate.isInitialized) teammate.close()
      } finally {
        if (::creator.isInitialized) creator.close()
      }
    }
  }

  @Test
  fun suggestionIsApprovedByTwoMembersAndScheduledManually() {
    launchApp()
    val origin = openTripAs(creator)
    openAddForm(R.string.trip_add_suggestion, Route.NEW_SUGGESTION)
    fillPlaceDetails(suggestionName)
    clickTag(ActivityFormTestTags.SUBMIT)
    compose.waitFor(hasTestTag(C.Tag.votes_suggestions_heading))
    assertSame(origin, awaitDestination(Route.TRIP_DETAILS))
    compose.onNodeWithText(text(R.string.trip_details_votes)).assertIsSelected()
    assertSuggestionDetails()

    val suggestion = serverDocuments(creator, "activities").single()
    val vote = serverDocuments(creator, "votes").single()
    assertSuggestionRecord(suggestion, vote.id)
    assertEquals(initialSuggestionVoteId(suggestion.id), vote.id)
    assertEquals(suggestion.id, vote.getString("suggestionId"))
    assertEquals(tripId, vote.getString("tripId"))
    assertEquals(creator.uid, vote.getString("createdByUserId"))
    assertEquals("OPEN", vote.getString("status"))
    assertNull(vote.getString("parentVoteId"))
    val options = vote.get("options") as List<*>
    assertEquals(
        listOf("YES" to "Yes", "NO" to "No"),
        options.map {
          val option = it as Map<*, *>
          option["uid"] to option["name"]
        },
    )
    assertEmptyPlan(suggestion.id)

    openTripAs(teammate)
    openVotes()
    assertSuggestionDetails()
    castYes(vote.id)
    assertCounts(vote.id, 1)
    assertBallots(teammate, vote.id, setOf(teammate.uid))

    openTripAs(creator)
    openVotes()
    assertCounts(vote.id, 1)
    castYes(vote.id)
    assertCounts(vote.id, 2)
    assertBallots(creator, vote.id, setOf(creator.uid, teammate.uid))
    closeWithTeammateObserving(vote.id)
    assertApproved()
    assertCounts(vote.id, 2)

    openTripAs(teammate)
    openVotes()
    assertApproved()
    assertCounts(vote.id, 2)
    assertEmptyPlan(suggestion.id)

    val activityName = "Market lunch"
    openAddForm(R.string.trip_add_activity, Route.NEW_ACTIVITY)
    fillPlaceDetails(activityName)
    clickTag(ActivityFormTestTags.TIME, scroll = true)
    compose.waitFor(hasTestTag(ActivityFormTestTags.TIME_DIALOG))
    compose.onNodeWithText(text(R.string.activity_form_dialog_confirm)).performClick()
    compose.waitUntilGone(hasTestTag(ActivityFormTestTags.TIME_DIALOG))
    clickTag(ActivityFormTestTags.SUBMIT)
    awaitDestination(Route.TRIP_DETAILS)

    val activities = serverDocuments(teammate, "activities")
    assertEquals(2, activities.size)
    assertSuggestionRecord(activities.single { it.id == suggestion.id }, vote.id)
    val accepted = activities.single { it.id != suggestion.id }
    assertEquals("ACCEPTED", accepted.getString("activityType"))
    assertEquals(activityName, accepted.getString("name"))
    assertEquals(teammate.uid, accepted.getString("createdByUserId"))
    assertEquals(
        scheduledStart.toInstant(),
        accepted.getTimestamp("startTime")?.toDate()?.toInstant(),
    )
    assertEquals(suggestion.get("location"), accepted.get("location"))
    assertNull(accepted.getString("linkedVoteId"))

    val row = C.Tag.itineraryActivity(accepted.id)
    compose.waitFor(hasTestTag(row))
    val context = compose.activity
    val skeleton = if (DateFormat.is24HourFormat(context)) "Hm" else "hm"
    val time = bestPatternFormatter(context.resources.configuration.locales[0], skeleton)
    compose.onNodeWithTag(row).assertIsDisplayed()
    for (label in listOf(activityName, place.name, time.format(scheduledStart))) {
      compose
          .onNode(hasAnyAncestor(hasTestTag(row)) and hasText(label), useUnmergedTree = true)
          .assertIsDisplayed()
    }
    compose.onNodeWithTag(C.Tag.itineraryActivity(suggestion.id)).assertDoesNotExist()

    openVotes()
    assertApproved()
    val closed = serverDocuments(teammate, "votes").single()
    assertEquals(vote.id, closed.id)
    assertEquals(suggestion.id, closed.getString("suggestionId"))
    assertEquals("CLOSED", closed.getString("status"))
    assertBallots(teammate, vote.id, setOf(creator.uid, teammate.uid))
  }

  private fun launchApp() {
    compose.setContent {
      session.value?.let { member ->
        key(member.uid) {
          nav = rememberNavController()
          val auth = remember { AuthRepositoryFirebase(member.auth) }
          val activities = remember { ActivityRepositoryFirestore(member.db) { member.auth.uid } }
          val votes = remember { VoteRepositoryFirestore(member.db) }
          val places = remember {
            FakePlaceRepository(search = { _, _ -> listOf(candidate) }, resolve = { place })
          }
          RoamigoTheme {
            TestRoamigoApp(
                navController = nav,
                authRepository = auth,
                tripRepository = member.trips,
                userRepository = member.users,
                friendRepository = member.friends,
                destinationRepository = remember { FakeDestinationRepository() },
                activityRepository = activities,
                suggestionVoteRepository = activities,
                voteRepository = votes,
                placeRepository = places,
            )
          }
        }
      }
    }
  }

  private fun openTripAs(member: EmulatorMember): NavBackStackEntry {
    compose.runOnIdle { session.value = member }
    compose.waitFor(hasTestTag(C.Tag.trips_main_trip_card))
    awaitDestination(Route.TRIPS)
    clickTag(C.Tag.trips_main_trip_card)
    return awaitDestination(Route.TRIP_DETAILS).also { assertEquals(tripId, it.tripIdOrNull()) }
  }

  private fun openAddForm(label: Int, route: String) {
    clickTag(C.Tag.trip_add_button)
    val option = hasAnyAncestor(hasTestTag(C.Tag.trip_add_sheet)) and hasText(text(label))
    compose.waitFor(option)
    compose.onNode(option).performClick()
    awaitDestination(route)
  }

  private fun fillPlaceDetails(name: String) {
    compose.waitFor(hasTestTag(ActivityFormTestTags.NAME))
    compose.onNodeWithTag(ActivityFormTestTags.NAME).performTextInput(name)
    compose
        .onNodeWithTag(ActivityFormTestTags.DESCRIPTION)
        .performScrollTo()
        .performTextInput(description)
    compose.onNodeWithTag(ActivityFormTestTags.PLACE).performScrollTo().performClick()
    compose.waitFor(hasTestTag(PlacePickerTestTags.QUERY))
    compose.onNodeWithTag(PlacePickerTestTags.QUERY).performTextInput("market")
    clickTag(PlacePickerTestTags.candidate(candidate.id))
    compose.waitFor(hasTestTag(PlacePickerTestTags.SELECTED))
    clickTag(PlacePickerTestTags.CONFIRM)
    compose.waitUntilGone(hasTestTag(PlacePickerTestTags.CONFIRM))
    compose.waitFor(hasTestTag(ActivityFormTestTags.SCREEN))
  }

  private fun openVotes() {
    compose.waitFor(hasText(text(R.string.trip_details_votes)))
    compose.onNodeWithText(text(R.string.trip_details_votes)).performClick()
    compose.waitFor(hasTestTag(C.Tag.votes_suggestions_heading))
  }

  private fun assertSuggestionDetails() {
    listOf(
            suggestionName,
            place.name,
            description,
            text(R.string.suggestions_author, creator.displayName),
        )
        .forEach { detail ->
          compose.waitFor(hasText(detail))
          compose.onNodeWithText(detail).assertIsDisplayed()
        }
  }

  private fun assertEmptyPlan(suggestionId: String) {
    compose.onNodeWithText(text(R.string.trip_details_tab)).performClick()
    compose.waitFor(hasText(text(R.string.itinerary_empty_trip)))
    compose.onNodeWithTag(C.Tag.itineraryActivity(suggestionId)).assertDoesNotExist()
  }

  private fun castYes(voteId: String) {
    clickTag(C.Tag.voteAction(voteId), scroll = true)
    val inDialog = hasAnyAncestor(hasTestTag(C.Tag.vote_dialog))
    val yes = inDialog and hasText("Yes")
    val no = inDialog and hasText("No")
    compose.waitFor(yes and isEnabled())
    compose.onAllNodes(yes).assertCountEquals(1)
    compose.onAllNodes(no).assertCountEquals(1)
    compose.onNode(yes).performClick()
    val submit = inDialog and hasText(text(R.string.vote_submit)) and isEnabled()
    compose.waitFor(submit)
    compose.onNode(submit).performClick()
    compose.waitUntilGone(hasTestTag(C.Tag.vote_dialog))
    val saved = hasText(text(R.string.vote_saved))
    compose.waitFor(saved)
    compose
        .onNode(hasClickAction() and hasAnyAncestor(hasTestTag(C.Tag.votes_snackbar)))
        .performClick()
    compose.waitUntilGone(saved)
  }

  private fun assertCounts(voteId: String, yes: Int) {
    listOf("YES" to yes, "NO" to 0).forEach { (option, count) ->
      val label = compose.activity.resources.getQuantityString(R.plurals.vote_count, count, count)
      val matcher = hasTestTag(C.Tag.voteCount(voteId, option)) and hasText(label)
      compose.waitFor(matcher, useUnmergedTree = true)
    }
  }

  private fun closeWithTeammateObserving(voteId: String) {
    val open = CompletableDeferred<Unit>()
    val closed = CompletableDeferred<Unit>()
    val listener =
        trip(teammate).collection("votes").document(voteId).addSnapshotListener(
            MetadataChanges.INCLUDE
        ) { snapshot, error ->
          if (error != null) {
            open.completeExceptionally(error)
            closed.completeExceptionally(error)
          } else if (
              snapshot != null &&
                  !snapshot.metadata.isFromCache &&
                  !snapshot.metadata.hasPendingWrites()
          ) {
            when (snapshot.getString("status")) {
              "OPEN" -> open.complete(Unit)
              "CLOSED" -> closed.complete(Unit)
            }
          }
        }
    try {
      emulatorCall { open.await() }
      clickTag(C.Tag.closeVote(voteId), scroll = true)
      val confirm = hasTestTag(C.Tag.vote_close_confirm) and isEnabled()
      compose.waitFor(confirm)
      compose.onNode(confirm).performClick()
      emulatorCall { closed.await() }
      compose.waitUntilGone(hasTestTag(C.Tag.vote_close_dialog))
    } finally {
      listener.remove()
    }
  }

  private fun assertApproved() {
    val approved = text(R.string.suggestions_approved)
    compose.waitFor(hasText(approved))
    compose.onNodeWithText(approved).assertIsDisplayed()
  }

  private fun assertSuggestionRecord(suggestion: DocumentSnapshot, voteId: String) {
    assertEquals("SUGGESTION", suggestion.getString("activityType"))
    assertEquals(creator.uid, suggestion.getString("createdByUserId"))
    assertEquals(suggestionName, suggestion.getString("name"))
    assertEquals(description, suggestion.getString("description"))
    assertEquals(place.name, suggestion.getString("location.name"))
    assertEquals(place.latitude, suggestion.getDouble("location.latitude"))
    assertEquals(place.longitude, suggestion.getDouble("location.longitude"))
    assertEquals(voteId, suggestion.getString("linkedVoteId"))
    assertNull(suggestion.getTimestamp("startTime"))
  }

  private fun assertBallots(member: EmulatorMember, voteId: String, voters: Set<String>) {
    val ballots = emulatorCall {
      trip(member)
          .collection("votes")
          .document(voteId)
          .collection("ballots")
          .get(Source.SERVER)
          .await()
          .documents
    }
    assertEquals(voters.size, ballots.size)
    assertEquals(voters, ballots.map { it.id }.toSet())
    ballots.forEach {
      assertEquals(it.id, it.getString("userId"))
      assertEquals("YES", it.getString("optionId"))
    }
  }

  private fun serverDocuments(member: EmulatorMember, collection: String) = emulatorCall {
    trip(member).collection(collection).get(Source.SERVER).await().documents
  }

  private fun trip(member: EmulatorMember) = member.db.collection("trips").document(tripId)

  private fun clickTag(tag: String, scroll: Boolean = false) {
    val enabled = hasTestTag(tag) and isEnabled()
    compose.waitFor(enabled)
    val node = compose.onNode(enabled)
    if (scroll) node.performScrollTo()
    node.performClick()
  }

  private fun awaitDestination(route: String): NavBackStackEntry {
    compose.waitUntil(timeoutMillis = 30_000) {
      compose.runOnUiThread {
        nav.currentBackStackEntry?.let {
          it.destination.route == route && it.lifecycle.currentState == Lifecycle.State.RESUMED
        } == true
      }
    }
    return compose.runOnIdle { requireNotNull(nav.currentBackStackEntry) }
  }

  private fun text(resourceId: Int, vararg args: Any) =
      compose.activity.getString(resourceId, *args)
}
