// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.creation

import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.Timestamp
import com.swent.roamigo.R
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.toLocalDate
import com.swent.roamigo.model.trip.*
import com.swent.roamigo.ui.components.rememberNotImplementedAction
import com.swent.roamigo.ui.isNotImplemented
import com.swent.roamigo.ui.theme.RoamigoTheme
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w800dp-h1600dp")
class TripReadyScreenTest {
  @get:Rule val rule = createComposeRule()

  private fun trip(): Trip {
    val start = LocalDate.of(2027, 1, 10).atStartOfDay(ZoneId.systemDefault()).toInstant()
    val end = LocalDate.of(2027, 1, 17).atStartOfDay(ZoneId.systemDefault()).toInstant()
    return Trip(
        "trip",
        "Lisbon → Porto",
        null,
        listOf(TripLocation(1.0, 2.0, "Lisbon"), TripLocation(3.0, 4.0, "Porto")),
        Timestamp(start.epochSecond, 0),
        Timestamp(end.epochSecond, 0),
        false,
        TravelMode.SOLO,
        1,
        "owner",
        listOf("owner"),
        TripStatus.PLANNED,
        Timestamp(start.epochSecond, 0),
    )
  }

  private fun ready(
      trip: Trip,
      canInvite: Boolean = true,
  ): TripReadyState.Ready {
    val start = trip.startDate.toLocalDate(ZoneId.systemDefault())
    val end = trip.endDate.toLocalDate(ZoneId.systemDefault())
    return TripReadyState.Ready(
        trip,
        start,
        end,
        java.time.temporal.ChronoUnit.DAYS.between(start, end) + 1,
        canInvite = canInvite,
    )
  }

  @Test
  fun summaryAndAllActionsAreAccessible() {
    rule.setContent { RoamigoTheme { TestTripReadyScreen(ready(trip()), null) } }
    rule
        .onNodeWithTag(TripReadyTestTags.TITLE)
        .assertIsDisplayed()
        .assertTextEquals("Your trip is ready!")
    rule.onNodeWithTag(TripReadyTestTags.ROUTE).assertTextEquals("Lisbon → Porto")
    rule.onNodeWithTag(TripReadyTestTags.SUMMARY).assertTextEquals("2 stops · 8 days")
    rule
        .onNodeWithTag(TripReadyTestTags.LOCATION, useUnmergedTree = true)
        .assertTextEquals("See the trip map")
    rule
        .onNodeWithText("Turn location sharing on from the Map tab", useUnmergedTree = true)
        .assertIsDisplayed()
    rule.onNodeWithTag(TripReadyTestTags.INVITE_CARD).performScrollTo().assertHasClickAction()
    rule.onNodeWithTag(TripReadyTestTags.SUGGEST_CARD).performScrollTo().assertHasClickAction()
    rule.onNodeWithTag(TripReadyTestTags.SHARE).performScrollTo().assertHasClickAction()
    rule.onNodeWithTag(TripReadyTestTags.LOCATION_CARD).performScrollTo().assertHasClickAction()
    rule
        .onNodeWithTag(TripReadyTestTags.ITINERARY)
        .performScrollTo()
        .assertTextEquals("Open trip detail")
        .assertHasClickAction()
  }

  @Test
  fun summaryUsesSingularForOneStopAndOneDay() {
    val oneDayTrip =
        trip().let { original ->
          original.copy(
              destinations = original.destinations.take(1),
              endDate = original.startDate,
          )
        }
    rule.setContent { RoamigoTheme { TestTripReadyScreen(ready(oneDayTrip), null) } }

    rule.onNodeWithTag(TripReadyTestTags.SUMMARY).assertTextEquals("1 stop · 1 day")
  }

  @Test
  fun backToTripsIsOfferedAndReturnsToTripsHome() {
    var returned = 0
    rule.setContent {
      RoamigoTheme {
        TripReadyScreen(
            state = ready(trip()),
            photo = null,
            onRetry = {},
            onInviteClick = null,
            onShareLocationClick = {},
            onOpenItineraryClick = {},
            onBackToTripsClick = { returned++ },
        )
      }
    }

    rule
        .onNodeWithTag(TripReadyTestTags.BACK_TO_TRIPS)
        .performScrollTo()
        .assertIsDisplayed()
        .assertTextEquals("Back to my trips")
        .performClick()
    assertEquals(1, returned)
  }

  @Test
  fun backToTripsStaysReachableWhenOtherActionsAreHidden() {
    rule.setContent { RoamigoTheme { TestTripReadyScreen(ready(trip()), null) } }

    rule.onNodeWithTag(TripReadyTestTags.BACK_TO_TRIPS).performScrollTo().assertHasClickAction()
  }

  @Test
  fun injectedInviteCallbackRunsWithoutPlaceholderMarker() {
    var invited = false
    rule.setContent {
      RoamigoTheme {
        TripReadyScreen(
            state = ready(trip()),
            photo = null,
            onRetry = {},
            onInviteClick = { invited = true },
            onSuggestClick = {},
            onShareLocationClick = {},
            onOpenItineraryClick = {},
            onBackToTripsClick = {},
            onShareTripClick = {},
        )
      }
    }

    rule
        .onNodeWithTag(TripReadyTestTags.INVITE_CARD)
        .performScrollTo()
        .assertHasClickAction()
        .assert(isNotImplemented.not())
        .performClick()
    assertTrue(invited)
  }

  @Test
  fun actionsWithoutCallbackAreHidden() {
    rule.setContent {
      RoamigoTheme {
        TripReadyScreen(
            state = ready(trip()),
            photo = null,
            onRetry = {},
            onInviteClick = {},
            onShareLocationClick = {},
            onOpenItineraryClick = {},
            onBackToTripsClick = {},
        )
      }
    }

    rule.onNodeWithTag(TripReadyTestTags.INVITE_CARD).performScrollTo().assertIsDisplayed()
    rule.onNodeWithTag(TripReadyTestTags.SUGGEST_CARD).assertDoesNotExist()
    rule.onNodeWithTag(TripReadyTestTags.SHARE).assertDoesNotExist()
  }

  @Test
  fun inviteIsHiddenWithoutPermissionOrCallback() {
    val state = mutableStateOf(ready(trip(), canInvite = false))
    val invite = mutableStateOf<(() -> Unit)?>({})

    rule.setContent {
      RoamigoTheme {
        TripReadyScreen(
            state = state.value,
            photo = null,
            onRetry = {},
            onInviteClick = invite.value,
            onShareLocationClick = {},
            onOpenItineraryClick = {},
            onBackToTripsClick = {},
            onShareTripClick = {},
        )
      }
    }

    rule.onNodeWithTag(TripReadyTestTags.INVITE_CARD).assertDoesNotExist()
    rule.onNodeWithTag(TripReadyTestTags.SHARE).performScrollTo().assertIsDisplayed()

    rule.runOnIdle {
      state.value = state.value.copy(canInvite = true)
      invite.value = null
    }

    rule.onNodeWithTag(TripReadyTestTags.INVITE_CARD).assertDoesNotExist()

    rule.runOnIdle { invite.value = {} }

    rule.onNodeWithTag(TripReadyTestTags.INVITE_CARD).performScrollTo().assertIsDisplayed()
  }

  @Test
  fun loadingThenErrorCanRetryAndShowTrip() {
    val gate = CompletableDeferred<Unit>()
    var fail = true
    val delegate = FakeTripRepository(trips = listOf(trip()))
    val repository =
        object : TripRepository by delegate {
          override suspend fun getTrip(tripId: String): Trip? {
            gate.await()
            if (fail) throw IllegalStateException("offline")
            return delegate.getTrip(tripId)
          }
        }
    rule.setContent { RoamigoTheme { TestTripReadyRoute(repository, null) } }
    rule.onNodeWithTag(TripReadyTestTags.LOADING).assertExists()
    gate.complete(Unit)
    rule.waitUntil(5_000) {
      rule.onAllNodesWithTag(TripReadyTestTags.ERROR).fetchSemanticsNodes().isNotEmpty()
    }
    val screenCenterX =
        rule.onRoot().fetchSemanticsNode().boundsInRoot.let { (it.left + it.right) / 2f }
    listOf(TripReadyTestTags.ERROR, TripReadyTestTags.RETRY).forEach { tag ->
      val bounds = rule.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
      assertEquals(screenCenterX, (bounds.left + bounds.right) / 2f, 1f)
    }
    fail = false
    rule.onNodeWithTag(TripReadyTestTags.RETRY).performClick()
    rule.waitUntil(5_000) {
      rule.onAllNodesWithTag("trip_ready").fetchSemanticsNodes().isNotEmpty()
    }
    rule.onNodeWithTag(TripReadyTestTags.ROUTE).assertTextEquals("Lisbon → Porto")
  }

  @Test
  fun loadedPhotoShowsAttribution() {
    val photo =
        Bundle().apply {
          putString(
              "url",
              "android.resource://com.swent.roamigo/${R.drawable.destination_placeholder}",
          )
          putString("creator", "Photographer")
          putString("title", "City skyline")
          putString("credit", "Credit line")
          putString("license", "CC BY")
          putString("source", "https://example.com/photo")
          putString("licenseUrl", "https://example.com/license")
        }
    rule.setContent { RoamigoTheme { TestTripReadyScreen(ready(trip()), photo) } }
    rule.waitUntil(5_000) {
      rule.onAllNodesWithTag(TripReadyTestTags.PHOTO_CREDITS).fetchSemanticsNodes().isNotEmpty()
    }
    rule.onNodeWithTag(TripReadyTestTags.PHOTO_CREDITS).performClick()
    rule.onNodeWithTag(TripReadyTestTags.PHOTO_TITLE).assertTextEquals("City skyline")
    rule.onNodeWithTag(TripReadyTestTags.PHOTO_CREATOR).assertTextEquals("Photo: Photographer")
    rule.onNodeWithTag(TripReadyTestTags.PHOTO_CREDIT).assertTextEquals("Credit line")
    rule.onNodeWithTag(TripReadyTestTags.PHOTO_CLOSE).performClick()
    rule.onNodeWithTag(TripReadyTestTags.PHOTO_TITLE).assertDoesNotExist()
  }

  @Test
  fun photoWithoutCreatorUsesPublicDomainCredit() {
    val photo =
        Bundle().apply {
          putString(
              "url",
              "android.resource://com.swent.roamigo/${R.drawable.destination_placeholder}",
          )
          putString("license", "Public domain")
        }
    rule.setContent { RoamigoTheme { TestTripReadyScreen(ready(trip()), photo) } }
    rule.waitUntil(5_000) {
      rule.onAllNodesWithTag(TripReadyTestTags.PHOTO_CREDITS).fetchSemanticsNodes().isNotEmpty()
    }
    rule.onNodeWithTag(TripReadyTestTags.PHOTO_CREDITS).performClick()
    val creator =
        RuntimeEnvironment.getApplication()
            .getString(R.string.destination_photo_public_domain_creator)
    rule
        .onNodeWithTag(TripReadyTestTags.PHOTO_CREATOR)
        .assertTextEquals(
            RuntimeEnvironment.getApplication()
                .getString(R.string.destination_photo_creator, creator)
        )
    rule.onNodeWithTag(TripReadyTestTags.PHOTO_CLOSE).performClick()
  }

  @Test
  fun invalidPhotoUsesPlaceholderWithoutCredits() {
    val photo = Bundle().apply { putString("url", "android.resource://com.swent.roamigo/0") }
    rule.setContent { RoamigoTheme { TestTripReadyScreen(ready(trip()), photo) } }
    rule.waitForIdle()
    rule.onNodeWithTag(TripReadyTestTags.TITLE).assertTextEquals("Your trip is ready!")
    rule.onNodeWithTag(TripReadyTestTags.PHOTO_CREDITS).assertDoesNotExist()
  }

  @Test
  fun changingRouteAccountDoesNotReusePreviousInvitationPermission() {
    val userId = mutableStateOf("owner")
    val gate = CompletableDeferred<Unit>()
    val delegate = FakeTripRepository(trips = listOf(trip()))
    var calls = 0

    val repository =
        object : TripRepository by delegate {
          override suspend fun getTrip(tripId: String): Trip? {
            calls++
            if (calls > 1) gate.await()
            return delegate.getTrip(tripId)
          }
        }

    rule.setContent { RoamigoTheme { TestTripReadyRoute(repository, null, userId.value) } }

    rule.onNodeWithTag(TripReadyTestTags.INVITE_CARD).performScrollTo().assertIsDisplayed()

    rule.runOnIdle { userId.value = "another-user" }

    rule.onNodeWithTag(TripReadyTestTags.LOADING).assertExists()
    rule.onNodeWithTag(TripReadyTestTags.INVITE_CARD).assertDoesNotExist()

    gate.complete(Unit)

    rule.waitUntil(5_000) {
      rule.onAllNodesWithTag(TripReadyTestTags.ITINERARY).fetchSemanticsNodes().isNotEmpty()
    }

    rule.onNodeWithTag(TripReadyTestTags.INVITE_CARD).assertDoesNotExist()
  }

  @Composable
  private fun TestTripReadyScreen(
      state: TripReadyState,
      photo: Bundle?,
      onRetry: () -> Unit = {},
  ) {
    val actions = rememberTripReadyTestActions()
    TripReadyScreen(
        state = state,
        photo = photo,
        onRetry = onRetry,
        onInviteClick = actions.onInviteClick,
        onSuggestClick = actions.onSuggestClick,
        onShareLocationClick = actions.onShareLocationClick,
        onOpenItineraryClick = actions.onOpenItineraryClick,
        onBackToTripsClick = actions.onBackToTripsClick,
        onShareTripClick = actions.onShareTripClick,
    )
  }

  @Composable
  private fun TestTripReadyRoute(
      tripRepository: TripRepository,
      photo: Bundle?,
      currentUserId: String = "owner",
  ) {
    val actions = rememberTripReadyTestActions()
    TripReadyRoute(
        tripRepository = tripRepository,
        tripId = "trip",
        photo = photo,
        onInviteClick = actions.onInviteClick,
        onSuggestClick = actions.onSuggestClick,
        onShareLocationClick = actions.onShareLocationClick,
        onOpenItineraryClick = actions.onOpenItineraryClick,
        onBackToTripsClick = actions.onBackToTripsClick,
        onShareTripClick = actions.onShareTripClick,
        currentUserId = currentUserId,
    )
  }

  @Composable
  private fun rememberTripReadyTestActions() =
      TripReadyTestActions(
          onInviteClick = rememberNotImplementedAction(),
          onSuggestClick = rememberNotImplementedAction(),
          onShareLocationClick = rememberNotImplementedAction(),
          onOpenItineraryClick = rememberNotImplementedAction(),
          onBackToTripsClick = rememberNotImplementedAction(),
          onShareTripClick = rememberNotImplementedAction(),
      )

  private data class TripReadyTestActions(
      val onInviteClick: () -> Unit,
      val onSuggestClick: () -> Unit,
      val onShareLocationClick: () -> Unit,
      val onOpenItineraryClick: () -> Unit,
      val onBackToTripsClick: () -> Unit,
      val onShareTripClick: () -> Unit,
  )
}
