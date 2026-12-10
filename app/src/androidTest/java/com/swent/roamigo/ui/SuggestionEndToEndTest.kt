// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui

import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.rememberLifecycleOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Source
import com.swent.roamigo.FirebaseEmulators
import com.swent.roamigo.R
import com.swent.roamigo.awaitDestination
import com.swent.roamigo.emulatorCall
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.authentication.AuthRepositoryFirebase
import com.swent.roamigo.model.authentication.FakeCredentialManager
import com.swent.roamigo.model.authentication.emulatorGoogleCredential
import com.swent.roamigo.model.destination.FakeDestinationRepository
import com.swent.roamigo.model.friends.FriendRepositoryFirestore
import com.swent.roamigo.model.place.FakePlaceRepository
import com.swent.roamigo.model.place.Place
import com.swent.roamigo.model.place.PlaceCandidate
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.TripDraft
import com.swent.roamigo.model.trip.TripRepositoryFirestore
import com.swent.roamigo.model.trip.activity.ActivityRepositoryFirestore
import com.swent.roamigo.model.trip.activity.initialSuggestionVoteId
import com.swent.roamigo.model.trip.inviting.EmulatorCallableInvoker
import com.swent.roamigo.model.trip.inviting.TripInvitationServiceFunctions
import com.swent.roamigo.model.trip.voting.VoteRepositoryFirestore
import com.swent.roamigo.model.users.UserRepositoryFirestore
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.authentication.AuthenticationScreenTestTags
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Drives two trip members through the production NavHost against the Firebase emulators. */
@RunWith(AndroidJUnit4::class)
class SuggestionEndToEndTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val uiSession = mutableStateOf<UiSession?>(null)
  private val session
    get() = checkNotNull(uiSession.value)

  private lateinit var observerApp: FirebaseApp
  private lateinit var observerAuth: FirebaseAuth
  private lateinit var observerDb: FirebaseFirestore
  private val creator = Account("Maya")
  private val teammate = Account("Alex")
  private lateinit var creatorId: String
  private lateinit var teammateId: String
  private val tripId = "suggestion-e2e-${UUID.randomUUID()}"
  private val tripName = "Lisbon market weekend"
  private val suggestionName = "Explore the market"
  private val description = "Try the food stalls together"
  private val place = Place("Time Out Market", "Lisbon", 38.707, -9.146, "PT")
  private val candidate = PlaceCandidate("market", place.name, place.address)
  private val zone = ZoneId.systemDefault()
  private val tripDay = LocalDate.now(zone)
  private val scheduledStart = tripDay.atTime(12, 0).atZone(zone)

  private fun setUpTrip() {
    setContent()
    creatorId = signInAtWelcome(creator)
    val inviteToken = emulatorCall {
      session.trips.createTrip(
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
      session.invitations.createLink(tripId).token
    }
    continueToTrips()
    signOutFromTrips()
    teammateId = signInAtWelcome(teammate)
    assertNotEquals(creatorId, teammateId)
    assertEquals(tripId, emulatorCall { session.invitations.accept(inviteToken) })
    continueToTrips()
  }

  @After
  fun tearDown() {
    try {
      disposeSession()
    } finally {
      if (::observerApp.isInitialized) {
        closeApp(
            observerApp,
            if (::observerAuth.isInitialized) observerAuth else null,
            if (::observerDb.isInitialized) observerDb else null,
        )
      }
    }
  }

  @Test
  fun suggestionIsApprovedByTwoMembersAndScheduledManually() {
    setUpTrip()
    val origin = openTripAs(creator)
    openAddForm(R.string.trip_add_suggestion, Route.NEW_SUGGESTION)
    fillPlaceDetails(suggestionName)
    clickTag(ActivityFormTestTags.SUBMIT)
    compose.waitFor(hasTestTag(C.Tag.votes_suggestions_heading))
    assertSame(origin, awaitDestination(Route.TRIP_DETAILS))
    compose.onNodeWithText(text(R.string.trip_details_votes)).assertIsSelected()

    val suggestion = serverDocuments("activities").single()
    val vote = serverDocuments("votes").single()
    assertSuggestionRecord(suggestion, vote.id)
    assertEquals(initialSuggestionVoteId(suggestion.id), vote.id)
    assertEquals(suggestion.id, vote.getString("suggestionId"))
    assertEquals(tripId, vote.getString("tripId"))
    assertEquals(creatorId, vote.getString("createdByUserId"))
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
    scrollToListItem(hasScrollToKeyAction(), vote.id)
    assertSuggestionDetails()
    assertEmptyPlan(suggestion.id)

    openTripAs(teammate)
    openVotes(vote.id)
    assertSuggestionDetails()
    castYes(vote.id)
    assertCounts(vote.id, 1)
    assertBallots(vote.id, setOf(teammateId))
    startTeammateObserver()

    openTripAs(creator)
    openVotes(vote.id)
    assertCounts(vote.id, 1)
    castYes(vote.id)
    assertCounts(vote.id, 2)
    assertBallots(vote.id, setOf(creatorId, teammateId))
    closeWithTeammateObserving(vote.id)
    assertApproved()
    assertCounts(vote.id, 2)

    openTripAs(teammate)
    openVotes(vote.id)
    assertApproved()
    assertCounts(vote.id, 2)
    assertEmptyPlan(suggestion.id)

    val activityName = "Market lunch"
    openAddForm(R.string.trip_add_activity, Route.NEW_ACTIVITY)
    fillPlaceDetails(activityName)
    // The default trip-start date and picker time (DEFAULT_PICKER_HOUR, 12:00) give scheduledStart.
    clickTag(ActivityFormTestTags.TIME, scroll = true)
    compose.waitFor(hasTestTag(ActivityFormTestTags.TIME_DIALOG))
    compose.onNodeWithText(text(R.string.activity_form_dialog_confirm)).performClick()
    compose.waitUntilGone(hasTestTag(ActivityFormTestTags.TIME_DIALOG))
    clickTag(ActivityFormTestTags.SUBMIT)
    awaitDestination(Route.TRIP_DETAILS)

    val activities = serverDocuments("activities")
    assertEquals(2, activities.size)
    assertSuggestionRecord(activities.single { it.id == suggestion.id }, vote.id)
    val accepted = activities.single { it.id != suggestion.id }
    assertEquals("ACCEPTED", accepted.getString("activityType"))
    assertEquals(activityName, accepted.getString("name"))
    assertEquals(teammateId, accepted.getString("createdByUserId"))
    assertEquals(
        scheduledStart.toInstant(),
        accepted.getTimestamp("startTime")?.toDate()?.toInstant(),
    )
    assertEquals(suggestion.get("location"), accepted.get("location"))
    assertNull(accepted.getString("linkedVoteId"))

    val row = C.Tag.itineraryActivity(accepted.id)
    scrollToListItem(hasTestTag(C.Tag.itinerary_list), accepted.id)
    val context = compose.activity
    val skeleton = if (DateFormat.is24HourFormat(context)) "Hm" else "hm"
    val time = bestPatternFormatter(context.resources.configuration.locales[0], skeleton)
    assertDisplayedAfterScroll(hasTestTag(row))
    for (label in listOf(activityName, place.name, time.format(scheduledStart))) {
      assertDisplayedAfterScroll(
          hasAnyAncestor(hasTestTag(row)) and hasText(label),
          useUnmergedTree = true,
      )
    }
    compose.onNodeWithTag(C.Tag.itineraryActivity(suggestion.id)).assertDoesNotExist()

    openVotes(vote.id)
    assertApproved()
    val closed = serverDocuments("votes").single()
    assertEquals(vote.id, closed.id)
    assertEquals(suggestion.id, closed.getString("suggestionId"))
    assertEquals("CLOSED", closed.getString("status"))
    assertBallots(vote.id, setOf(creatorId, teammateId))
    signOutFromTrips()
  }

  private fun setContent() {
    compose.setContent {
      uiSession.value?.let { current ->
        key(current) {
          val lifecycleOwner = rememberLifecycleOwner()
          CompositionLocalProvider(
              LocalLifecycleOwner provides lifecycleOwner,
              LocalViewModelStoreOwner provides current,
          ) {
            val nav = rememberNavController()
            SideEffect { current.nav = nav }
            RoamigoTheme {
              TestRoamigoApp(
                  navController = nav,
                  authRepository = current.authRepository,
                  credentialManager = current.credentialManager,
                  tripRepository = current.trips,
                  userRepository = current.users,
                  friendRepository = current.friends,
                  destinationRepository = current.destinations,
                  activityRepository = current.activities,
                  suggestionVoteRepository = current.activities,
                  voteRepository = current.votes,
                  placeRepository = current.places,
              )
            }
          }
        }
      }
    }
  }

  private fun startSession(account: Account): UiSession {
    check(uiSession.value == null)
    val app = FirebaseEmulators.newApp(compose.activity, "$tripId-${UUID.randomUUID()}")
    var auth: FirebaseAuth? = null
    var db: FirebaseFirestore? = null
    val current =
        try {
          val clientAuth = FirebaseEmulators.auth(app).also { auth = it }
          val clientDb = FirebaseEmulators.firestore(app).also { db = it }
          UiSession(
              app,
              clientAuth,
              clientDb,
              FakeCredentialManager(compose.activity, account.credential),
          )
        } catch (failure: Throwable) {
          runCatching { closeApp(app, auth, db) }.exceptionOrNull()?.let(failure::addSuppressed)
          throw failure
        }
    uiSession.value = current
    return current
  }

  private fun disposeSession() {
    val current = uiSession.value ?: return
    try {
      uiSession.value = null
      compose.waitForIdle()
    } finally {
      try {
        // Includes app-level ViewModels and the NavHost's destination ViewModel stores.
        compose.runOnUiThread { current.viewModelStore.clear() }
      } finally {
        closeApp(current.app, current.auth, current.db)
      }
    }
  }

  private inner class UiSession(
      val app: FirebaseApp,
      val auth: FirebaseAuth,
      val db: FirebaseFirestore,
      val credentialManager: FakeCredentialManager,
  ) : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
    var nav: NavHostController? = null
    val authRepository = AuthRepositoryFirebase(auth)
    val trips = TripRepositoryFirestore(db) { auth.uid }
    val invitations =
        TripInvitationServiceFunctions(
            currentUser = { auth.currentUser },
            invoker = EmulatorCallableInvoker(auth),
        )
    val activities = ActivityRepositoryFirestore(db) { auth.uid }
    val votes = VoteRepositoryFirestore(db)
    val users = UserRepositoryFirestore(db, auth) {}
    val friends = FriendRepositoryFirestore(db, auth)
    val destinations = FakeDestinationRepository()
    val places = FakePlaceRepository(search = { _, _ -> listOf(candidate) }, resolve = { place })
  }

  private fun signInAtWelcome(account: Account): String {
    val current = startSession(account)
    val auth = current.auth
    val credentialManager = current.credentialManager
    assertNull(auth.currentUser)
    val requestsBefore = compose.runOnIdle { credentialManager.requests }
    compose.waitFor(hasTestTag(AuthenticationScreenTestTags.signInButton))
    awaitDestination(Route.AUTHENTICATION)
    clickTag(AuthenticationScreenTestTags.signInButton, scroll = true)
    compose.waitFor(hasTestTag(C.Tag.permissions_continue))
    val user = requireNotNull(auth.currentUser)
    assertEquals(account.email, user.email)
    assertFalse(user.isAnonymous)
    assertEquals(requestsBefore + 1, credentialManager.requests)
    return user.uid
  }

  private fun continueToTrips() {
    awaitDestination(Route.PERMISSIONS)
    clickTag(C.Tag.permissions_continue)
    awaitDestination(Route.TRIPS)
  }

  private fun signOutFromTrips() {
    val current = session
    val credentialManager = current.credentialManager
    if (compose.runOnIdle { current.nav?.currentDestination?.route } == Route.TRIP_DETAILS) {
      compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
      awaitDestination(Route.TRIPS)
    }
    val clearsBefore = compose.runOnIdle { credentialManager.clearRequests }
    clickTag(C.Tag.trips_profile_avatar)
    awaitDestination(Route.PROFILE)
    clickTag(C.Tag.profile_log_out)
    clickTag(C.Tag.profile_log_out_confirm)
    awaitDestination(Route.AUTHENTICATION)
    assertNull(current.auth.currentUser)
    assertEquals(clearsBefore + 1, credentialManager.clearRequests)
    disposeSession()
  }

  private fun openTripAs(account: Account): NavBackStackEntry {
    signOutFromTrips()
    val uid = signInAtWelcome(account)
    assertEquals(if (account == creator) creatorId else teammateId, uid)
    continueToTrips()
    clickTag(C.Tag.trips_main_trip_card)
    return awaitDestination(Route.TRIP_DETAILS).also { assertEquals(tripId, it.tripIdOrNull()) }
  }

  private fun startTeammateObserver() {
    // The app signs out to switch accounts. A separate client observes as the same teammate.
    observerApp = FirebaseEmulators.newApp(compose.activity, "$tripId-observer")
    observerAuth = FirebaseEmulators.auth(observerApp)
    observerDb = FirebaseEmulators.firestore(observerApp)
    val user = emulatorCall {
      AuthRepositoryFirebase(observerAuth).signInWithGoogle(teammate.credential).getOrThrow()
    }
    assertEquals(teammateId, user.uid)
  }

  private fun closeApp(app: FirebaseApp, auth: FirebaseAuth?, db: FirebaseFirestore?) {
    try {
      try {
        if (db != null) emulatorCall { db.terminate().await() }
      } finally {
        auth?.signOut()
      }
    } finally {
      app.delete()
    }
  }

  private class Account(val displayName: String) {
    private val subject = UUID.randomUUID().toString()
    val email = "$subject@example.test"
    val credential
      get() = emulatorGoogleCredential(subject, email, displayName)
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
    clickTag(PlacePickerTestTags.candidate(candidate.id), scroll = true)
    compose.waitFor(hasTestTag(PlacePickerTestTags.SELECTED))
    clickTag(PlacePickerTestTags.CONFIRM)
    compose.waitUntilGone(hasTestTag(PlacePickerTestTags.CONFIRM))
    compose.waitFor(hasTestTag(ActivityFormTestTags.SCREEN))
  }

  private fun openVotes(voteId: String) {
    compose.waitFor(hasText(text(R.string.trip_details_votes)))
    compose.onNodeWithText(text(R.string.trip_details_votes)).performClick()
    scrollToListItem(hasScrollToKeyAction(), voteId)
  }

  private fun assertSuggestionDetails() {
    listOf(
            suggestionName,
            place.name,
            description,
            text(R.string.suggestions_author, creator.displayName),
        )
        .forEach { detail -> assertDisplayedAfterScroll(hasText(detail), useUnmergedTree = true) }
  }

  private fun assertEmptyPlan(suggestionId: String) {
    compose.onNodeWithText(text(R.string.trip_details_tab)).performClick()
    assertDisplayedAfterScroll(hasText(text(R.string.itinerary_empty_trip)))
    compose.onNodeWithTag(C.Tag.itineraryActivity(suggestionId)).assertDoesNotExist()
  }

  private fun castYes(voteId: String) {
    val castVote = hasTestTag(C.Tag.voteAction(voteId)) and hasText(text(R.string.votes_cast_vote))
    compose.waitFor(castVote and isEnabled())
    compose.onNode(castVote and isEnabled()).performScrollTo().performClick()
    val inDialog = hasAnyAncestor(hasTestTag(C.Tag.vote_dialog))
    val yes = inDialog and hasText("Yes")
    val no = inDialog and hasText("No")
    compose.waitFor(yes and isEnabled())
    compose.onAllNodes(yes).assertCountEquals(1)
    compose.onAllNodes(no).assertCountEquals(1)
    assertDisplayedAfterScroll(no)
    compose.onNode(yes).performScrollTo().assertIsDisplayed().performClick()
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
      assertDisplayedAfterScroll(matcher, useUnmergedTree = true)
    }
  }

  private fun closeWithTeammateObserving(voteId: String) {
    val open = CompletableDeferred<Unit>()
    val closed = CompletableDeferred<Unit>()
    val listener =
        trip(observerDb).collection("votes").document(voteId).addSnapshotListener(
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
    assertDisplayedAfterScroll(hasText(text(R.string.suggestions_approved)), useUnmergedTree = true)
  }

  private fun scrollToListItem(list: SemanticsMatcher, key: String) {
    // The item can have a key before LazyColumn composes its content into the semantics tree.
    val containsKey =
        SemanticsMatcher("list contains item with key $key") {
          (it.config.getOrNull(SemanticsProperties.IndexForKey)?.invoke(key) ?: -1) >= 0
        }
    val readyList = list and containsKey
    compose.waitFor(readyList)
    compose.onNode(readyList).performScrollToKey(key)
  }

  private fun assertDisplayedAfterScroll(
      matcher: SemanticsMatcher,
      useUnmergedTree: Boolean = false,
  ) {
    compose.waitFor(matcher, useUnmergedTree)
    compose.onNode(matcher, useUnmergedTree).performScrollTo().assertIsDisplayed()
  }

  private fun assertSuggestionRecord(suggestion: DocumentSnapshot, voteId: String) {
    assertEquals("SUGGESTION", suggestion.getString("activityType"))
    assertEquals(creatorId, suggestion.getString("createdByUserId"))
    assertEquals(suggestionName, suggestion.getString("name"))
    assertEquals(description, suggestion.getString("description"))
    assertEquals(place.name, suggestion.getString("location.name"))
    assertEquals(place.latitude, suggestion.getDouble("location.latitude"))
    assertEquals(place.longitude, suggestion.getDouble("location.longitude"))
    assertEquals(voteId, suggestion.getString("linkedVoteId"))
    assertNull(suggestion.getTimestamp("startTime"))
  }

  private fun assertBallots(voteId: String, voters: Set<String>) {
    val ballots = emulatorCall {
      trip(session.db)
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

  private fun serverDocuments(collection: String) = emulatorCall {
    trip(session.db).collection(collection).get(Source.SERVER).await().documents
  }

  private fun trip(firestore: FirebaseFirestore) = firestore.collection("trips").document(tripId)

  private fun clickTag(tag: String, scroll: Boolean = false) {
    val enabled = hasTestTag(tag) and isEnabled()
    compose.waitFor(enabled)
    val node = compose.onNode(enabled)
    if (scroll) node.performScrollTo()
    node.performClick()
  }

  private fun awaitDestination(route: String): NavBackStackEntry =
      compose.awaitDestination(route) { uiSession.value?.nav }

  private fun text(resourceId: Int, vararg args: Any) =
      compose.activity.getString(resourceId, *args)
}
