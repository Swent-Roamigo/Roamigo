// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.itinerary

import android.content.Context
import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.place.PlacePhoto
import com.swent.roamigo.model.trip.activity.ActivitySyncFailure
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.theme.RoamigoTheme
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rUS-w390dp-h844dp")
class ItineraryScreenTest {
  @get:Rule val composeRule = createComposeRule()

  private val sat = LocalDate.of(2026, 10, 10)
  private val sun = sat.plusDays(1)
  private val belem = ItineraryActivity("belem", "Belém Tower", place("Belém"), LocalTime.of(9, 30))
  private val lx = ItineraryActivity("lx", "LX Factory", place("Alcântara"), LocalTime.of(14, 0))

  private fun ready(
      activities: List<ItineraryActivity> = listOf(belem, lx),
      hasActivities: Boolean = true,
      refreshFailed: Boolean = false,
      waitingSuggestions: Int = 0,
  ) =
      ItineraryUiState.Ready(
          listOf(sat, sun),
          sun,
          activities,
          hasActivities,
          refreshFailed,
          waitingSuggestions,
      )

  private fun show(
      state: ItineraryUiState,
      onSelectDay: (LocalDate) -> Unit = {},
      onRetry: () -> Unit = {},
      onAddActivity: ((LocalDate?) -> Unit)? = {},
      onOpenVotes: () -> Unit = {},
      onOpenActivity: ((String) -> Unit)? = null,
      removalMessage: RemovalMessage? = null,
      onUndoRemoval: (PendingActivityRemoval) -> Unit = {},
      onRemovalMessageShown: (PendingActivityRemoval) -> Unit = {},
      isOffline: Boolean = false,
      onDismissSyncFailure: (String) -> Unit = {},
      onDismissUnplacedFailures: () -> Unit = {},
  ) {
    composeRule.setContent {
      RoamigoTheme {
        ItineraryScreen(
            state,
            onSelectDay,
            onRetry,
            onAddActivity,
            onOpenVotes,
            onOpenActivity = onOpenActivity,
            removalMessage = removalMessage,
            onUndoRemoval = onUndoRemoval,
            onRemovalMessageShown = onRemovalMessageShown,
            isOffline = isOffline,
            onDismissSyncFailure = onDismissSyncFailure,
            onDismissUnplacedFailures = onDismissUnplacedFailures,
        )
      }
    }
  }

  private fun place(name: String) = TripLocation(38.7, -9.1, name)

  private fun showWithPhotos(
      activities: List<ItineraryActivity>,
      opened: MutableList<String> = mutableListOf(),
  ) {
    val uriHandler =
        object : UriHandler {
          override fun openUri(uri: String) {
            opened += uri
          }
        }
    composeRule.setContent {
      CompositionLocalProvider(
          LocalInspectionMode provides true,
          LocalUriHandler provides uriHandler,
      ) {
        RoamigoTheme { ItineraryScreen(ready(activities), {}, {}, {}, {}) }
      }
    }
  }

  private val creditLabel = "Photo of Belém. Open its source and license"
  private val photo =
      PlacePhoto(
          "https://upload.wikimedia.org/belem.jpg",
          "https://en.wikipedia.org/wiki/File:Belem.jpg",
      )

  @Test
  fun aRowWithAPhotoOffersItsSourceAndLicense() {
    val opened = mutableListOf<String>()
    showWithPhotos(listOf(belem.copy(photo = photo), lx), opened)

    composeRule.onNodeWithContentDescription(creditLabel).performClick()

    composeRule.runOnIdle { assertEquals(listOf(photo.sourceUrl), opened) }
  }

  @Test
  fun aFoundPhotoSitsOnTheSamePlaceIconThatShowsWhileItLoadsOrFailsToLoad() {
    showWithPhotos(listOf(belem.copy(photo = photo), lx))

    // One icon under Belém's photo and one for LX Factory, which has none: no blank box.
    composeRule
        .onAllNodesWithTag(C.Tag.itinerary_place_icon, useUnmergedTree = true)
        .assertCountEquals(2)
  }

  @Test
  fun aRowWithoutAPhotoStaysCompleteAndOffersNoCredit() {
    showWithPhotos(listOf(belem, lx))

    composeRule.onNodeWithText("Belém Tower").assertIsDisplayed()
    composeRule.onNodeWithText("Belém").assertIsDisplayed()
    composeRule.onAllNodesWithContentDescription("Photo of", substring = true).assertCountEquals(0)
  }

  @Test
  fun theCreditFollowsTheRowWhenItsPlaceChanges() {
    var rows by mutableStateOf(listOf(belem.copy(photo = photo)))
    composeRule.setContent {
      CompositionLocalProvider(LocalInspectionMode provides true) {
        RoamigoTheme { ItineraryScreen(ready(rows), {}, {}, {}, {}) }
      }
    }
    composeRule.onNodeWithContentDescription(creditLabel).assertIsDisplayed()

    // The same activity, now at another place with its own photo: the old credit must not stay.
    rows = listOf(belem.copy(location = place("Park Güell"), photo = photo.copy(sourceUrl = "x")))

    composeRule.onNodeWithContentDescription(creditLabel).assertDoesNotExist()
    composeRule
        .onNodeWithContentDescription("Photo of Park Güell. Open its source and license")
        .assertIsDisplayed()
  }

  @Test
  fun aRemovedActivityIsNamedAndCanBeUndone() {
    val removal = PendingActivityRemoval("trip-1", "lunch", "Lunch")
    val undone = mutableListOf<PendingActivityRemoval>()
    show(
        ready(),
        removalMessage = RemovalMessage.Undoable(removal),
        onUndoRemoval = { undone += it },
    )

    composeRule.onNodeWithText("Removed “Lunch”").assertIsDisplayed()
    composeRule.onNodeWithText("Undo").performClick()
    composeRule.runOnIdle { assertEquals(listOf(removal), undone) }
  }

  @Test
  fun theUndoSnackbarLeavesOnceTheRemovalIsStored() {
    val removal = PendingActivityRemoval("trip-1", "lunch", "Lunch")
    var message by mutableStateOf<RemovalMessage?>(RemovalMessage.Undoable(removal))
    var undone = 0
    composeRule.setContent {
      RoamigoTheme {
        ItineraryScreen(
            ready(),
            onSelectDay = {},
            onRetry = {},
            onAddActivity = {},
            onOpenVotes = {},
            removalMessage = message,
            onUndoRemoval = { undone++ },
        )
      }
    }
    composeRule.onNodeWithText("Removed “Lunch”").assertIsDisplayed()

    message = null

    composeRule.onNodeWithText("Removed “Lunch”").assertDoesNotExist()
    composeRule.runOnIdle { assertEquals(0, undone) }
  }

  @Test
  fun aFailedRemovalIsToldOnce() {
    val removal = PendingActivityRemoval("trip-1", "lunch", "Lunch")
    val shown = mutableListOf<PendingActivityRemoval>()
    show(
        ready(),
        removalMessage = RemovalMessage.Failed(removal),
        onRemovalMessageShown = { shown += it },
    )

    // Neutral, since the removal can also fail for reasons a better connection won't fix.
    composeRule.onNodeWithText("Couldn't remove “Lunch”. Try again later.").assertIsDisplayed()
    composeRule.onNodeWithContentDescription("Dismiss").performClick()
    composeRule.runOnIdle { assertEquals(listOf(removal), shown) }
  }

  @Test
  fun aFailedUndoTellsTheActivityStaysRemoved() {
    val removal = PendingActivityRemoval("trip-1", "lunch", "Lunch")
    show(ready(), removalMessage = RemovalMessage.Failed(removal, undo = true))

    composeRule
        .onNodeWithText("Couldn't undo removing “Lunch”, so it stays removed.")
        .assertIsDisplayed()
  }

  @Test
  fun tappingAnActivityOpensItForEditing() {
    val opened = mutableListOf<String>()
    show(ready(), onOpenActivity = { opened += it })

    composeRule
        .onNodeWithTag(C.Tag.itineraryActivity(lx.id))
        .onChildren()
        .filterToOne(hasClickAction())
        .assert(
            SemanticsMatcher("is labelled Edit activity") {
              it.config.getOrNull(SemanticsActions.OnClick)?.label == "Edit activity"
            }
        )
        .performClick()
    composeRule.runOnIdle { assertEquals(listOf(lx.id), opened) }
  }

  @Test
  fun activitiesCannotBeOpenedWhenThePlanCannotChange() {
    show(ready(), onOpenActivity = null)

    composeRule.onNodeWithTag(C.Tag.itineraryActivity(lx.id)).assertIsDisplayed()
    // The row itself and everything inside it, wherever a click action could be added.
    composeRule
        .onAllNodes(
            hasClickAction() and
                (hasTestTag(C.Tag.itineraryActivity(lx.id)) or
                    hasAnyAncestor(hasTestTag(C.Tag.itineraryActivity(lx.id))))
        )
        .assertCountEquals(0)
  }

  @Test
  fun showsDayChipsAndTheSelectedDaysActivitiesInOrder() {
    val selected = mutableListOf<LocalDate>()
    show(ready(), onSelectDay = { selected += it })

    composeRule.onNodeWithTag(C.Tag.itineraryDay(sun)).assertIsSelected()
    composeRule.onNodeWithTag(C.Tag.itineraryDay(sat)).assertIsNotSelected().performClick()
    composeRule.onNodeWithText("Sat 10").assertIsDisplayed()
    composeRule.onNodeWithText("Belém Tower").assertIsDisplayed()
    composeRule.onNodeWithText("Alcântara").assertIsDisplayed()
    // Some JDKs put a narrow no-break space before AM.
    composeRule.onNodeWithText("9:30", substring = true).assertIsDisplayed()
    composeRule.runOnIdle { assertEquals(listOf(sat), selected) }
  }

  @Test
  fun waitingSuggestionsOpenTheVotes() {
    var opened = 0
    show(ready(waitingSuggestions = 3), onOpenVotes = { opened++ })

    composeRule.onNodeWithText("3 suggestions waiting for votes").assertIsDisplayed().performClick()
    composeRule.runOnIdle { assertEquals(1, opened) }
  }

  @Test
  fun oneWaitingSuggestionUsesTheSingular() {
    show(ready(emptyList(), hasActivities = false, waitingSuggestions = 1))

    composeRule.onNodeWithText("1 suggestion waiting for votes").assertIsDisplayed()
  }

  @Test
  fun noWaitingSuggestionShowsNoSuggestionRow() {
    show(ready())

    composeRule.onNodeWithTag(C.Tag.itinerary_waiting_suggestions).assertDoesNotExist()
  }

  @Test
  fun aLaterSelectedDayKeepsThePreviousDayFullyInView() {
    // Enough days after the selection that the row can scroll it to the start.
    val days = (0L until 20L).map { sat.plusDays(it) }
    val selected = days[10]
    show(ItineraryUiState.Ready(days, selected, emptyList(), hasActivities = true))

    composeRule.onNodeWithTag(C.Tag.itineraryDay(selected)).assertIsSelected().assertIsDisplayed()
    val previous = composeRule.onNodeWithTag(C.Tag.itineraryDay(days[9])).getUnclippedBoundsInRoot()
    assertTrue("previous day is cut off at ${previous.left}", previous.left >= 0.dp)
  }

  @Test
  fun activityNamesLineUpWhateverTheWidthOfTheirTime() {
    val morning = ItineraryActivity("m", "Belém Tower", place("Belém"), LocalTime.of(9, 30))
    val noon =
        ItineraryActivity(
            "n",
            "Lunch at Time Out Market",
            place("Cais do Sodré"),
            LocalTime.of(12, 30),
        )
    show(ready(listOf(morning, noon)))

    // Each row merges its texts for TalkBack, so the names are read from the unmerged tree.

    val morningName =
        composeRule.onNodeWithText("Belém Tower", useUnmergedTree = true).getUnclippedBoundsInRoot()
    val noonName =
        composeRule
            .onNodeWithText("Lunch at Time Out Market", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
    assertEquals(noonName.left, morningName.left)
  }

  @Test
  fun dayChipsAnnounceTheFullDate() {
    show(ready())

    composeRule.onNodeWithContentDescription("Sunday, October 11, 2026").assertIsDisplayed()
  }

  @Test
  fun anEmptyTripInvitesToAddTheFirstActivityOnTheSelectedDay() {
    val adds = mutableListOf<LocalDate?>()
    show(ready(emptyList(), hasActivities = false), onAddActivity = { adds += it })

    composeRule
        .onNodeWithText("Nothing planned yet. Add the first activity for the group.")
        .assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.itinerary_add_activity).performClick()
    composeRule.runOnIdle { assertEquals(listOf<LocalDate?>(sun), adds) }
  }

  @Test
  fun anEmptyDayOfAPlannedTripOffersToAddOnThatDay() {
    val adds = mutableListOf<LocalDate?>()
    show(ready(emptyList(), hasActivities = true), onAddActivity = { adds += it })

    composeRule.onNodeWithText("Nothing planned this day.").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.itinerary_add_activity).assertIsDisplayed().performClick()
    composeRule.runOnIdle { assertEquals(listOf<LocalDate?>(sun), adds) }
  }

  @Test
  fun startTimesFollowTheSystem24HourSetting() {
    Settings.System.putString(
        ApplicationProvider.getApplicationContext<Context>().contentResolver,
        Settings.System.TIME_12_24,
        "24",
    )
    show(ready())

    composeRule.onNodeWithText("14:00").assertIsDisplayed()
    composeRule.onNodeWithText("PM", substring = true).assertDoesNotExist()
  }

  @Test
  fun aTripThatCannotBeFoundSaysSoWithoutARetry() {
    show(ItineraryUiState.TripNotFound)

    composeRule
        .onNodeWithText("We couldn't open this trip. It may be private or no longer available.")
        .assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.itinerary_retry).assertDoesNotExist()
  }

  @Test
  fun aReadOnlyTripOffersNoAddAction() {
    show(ready(emptyList(), hasActivities = false), onAddActivity = null)

    composeRule.onNodeWithTag(C.Tag.itinerary_add_activity).assertDoesNotExist()
  }

  @Test
  fun loadingThenErrorThenRetry() {
    val state = mutableStateOf<ItineraryUiState>(ItineraryUiState.Loading)
    var retries = 0
    composeRule.setContent {
      RoamigoTheme { ItineraryScreen(state.value, {}, { retries++ }, null, {}) }
    }
    composeRule.onNodeWithText("Loading the plan…").assertIsDisplayed()

    composeRule.runOnIdle { state.value = ItineraryUiState.Error }
    composeRule
        .onNodeWithText("We couldn't load the plan. Check your connection and try again.")
        .assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.itinerary_retry).performClick()
    composeRule.runOnIdle { assertEquals(1, retries) }
  }

  @Test
  fun aFailedRefreshKeepsThePlanAndOffersRetry() {
    var retries = 0
    show(ready(refreshFailed = true), onRetry = { retries++ })

    composeRule.onNodeWithText("The plan may be out of date.").assertIsDisplayed()
    composeRule.onNodeWithText("Belém Tower").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.itinerary_retry).performClick()
    composeRule.runOnIdle { assertEquals(1, retries) }
  }

  @Test
  fun offlineShowsOneBannerInsteadOfTheRefreshWarning() {
    show(ready(refreshFailed = true), isOffline = true)

    composeRule.onNodeWithTag(C.Tag.itinerary_offline_banner).assertIsDisplayed()
    composeRule.onNodeWithText("saved on this device", substring = true).assertIsDisplayed()
    composeRule.onNodeWithText("The plan may be out of date.").assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.itinerary_retry).assertDoesNotExist()
    composeRule.onNodeWithText("Belém Tower").assertIsDisplayed()
  }

  @Test
  fun aRefusedChangeIsToldUnderItsActivityAndCanBeDismissed() {
    val dismissed = mutableListOf<String>()
    val refused = lx.copy(syncFailure = ActivitySyncFailure.NotFound)
    show(ready(listOf(belem, refused)), onDismissSyncFailure = { dismissed += it })

    composeRule
        .onNodeWithTag(C.Tag.itinerarySyncFailure("lx"))
        .assert(hasAnyDescendant(hasText("Not saved: someone else removed this activity.")))
    composeRule.onNodeWithTag(C.Tag.itinerarySyncFailure("belem")).assertDoesNotExist()
    composeRule
        .onNodeWithContentDescription("Dismiss the unsaved change to LX Factory")
        .performClick()
    composeRule.runOnIdle { assertEquals(listOf("lx"), dismissed) }
  }

  @Test
  fun aDismissalThatFailedIsToldOnceAndKeepsTheNotice() {
    val refused = lx.copy(syncFailure = ActivitySyncFailure.NotFound)
    var state by mutableStateOf(ready(listOf(refused)).copy(dismissFailed = true))
    var shown = 0
    composeRule.setContent {
      RoamigoTheme {
        ItineraryScreen(
            state,
            onSelectDay = {},
            onRetry = {},
            onAddActivity = {},
            onOpenVotes = {},
            onDismissFailureShown = {
              shown++
              state = state.copy(dismissFailed = false)
            },
        )
      }
    }

    composeRule.onNodeWithText(DISMISS_FAILED).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.itinerarySyncFailure("lx")).assertIsDisplayed()
    composeRule.onNodeWithContentDescription("Dismiss").performClick()

    composeRule.onNodeWithText(DISMISS_FAILED).assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.itinerarySyncFailure("lx")).assertIsDisplayed()
    composeRule.runOnIdle { assertEquals(1, shown) }
  }

  @Test
  fun undoReplacesTheFailedDismissalMessageWhichComesBackAfterwards() {
    val removal = PendingActivityRemoval("trip-1", "lunch", "Lunch")
    var message by mutableStateOf<RemovalMessage?>(null)
    var shown = 0
    composeRule.setContent {
      RoamigoTheme {
        ItineraryScreen(
            ready().copy(dismissFailed = true),
            onSelectDay = {},
            onRetry = {},
            onAddActivity = {},
            onOpenVotes = {},
            removalMessage = message,
            onDismissFailureShown = { shown++ },
        )
      }
    }
    composeRule.onNodeWithText(DISMISS_FAILED).assertIsDisplayed()

    message = RemovalMessage.Undoable(removal)

    composeRule.onNodeWithText("Undo").assertIsDisplayed()
    composeRule.onNodeWithText(DISMISS_FAILED).assertDoesNotExist()
    composeRule.runOnIdle { assertEquals(0, shown) }

    message = null

    composeRule.onNodeWithText("Undo").assertDoesNotExist()
    composeRule.onNodeWithText(DISMISS_FAILED).assertIsDisplayed()
  }

  @Test
  fun eachRefusalReasonHasItsOwnMessage() {
    val messages =
        mapOf(
            ActivitySyncFailure.PermissionDenied to
                "Not saved: you can no longer change this trip.",
            ActivitySyncFailure.InvalidDetails to "Not saved: these details were refused.",
            ActivitySyncFailure.NotFound to "Not saved: someone else removed this activity.",
            ActivitySyncFailure.Conflict to
                "Not saved: this activity can no longer be changed this way.",
            ActivitySyncFailure.Unknown to "Not saved: something went wrong.",
        )
    var failure by mutableStateOf(ActivitySyncFailure.PermissionDenied)
    composeRule.setContent {
      RoamigoTheme {
        ItineraryScreen(ready(listOf(lx.copy(syncFailure = failure))), {}, {}, null, {})
      }
    }

    for ((reason, message) in messages) {
      composeRule.runOnIdle { failure = reason }
      composeRule
          .onNodeWithTag(C.Tag.itinerarySyncFailure("lx"))
          .assert(hasAnyDescendant(hasText(message)))
    }
  }

  @Test
  fun refusedChangesWithoutARowAreToldInOneLine() {
    var dismissals = 0
    show(
        ready().copy(unplacedFailures = setOf("cafe", "r1")),
        onDismissUnplacedFailures = { dismissals++ },
    )

    composeRule.onNodeWithText("2 changes made offline could not be saved.").assertIsDisplayed()
    composeRule.onNodeWithContentDescription("Dismiss the unsaved changes").performClick()
    composeRule.runOnIdle { assertEquals(1, dismissals) }
  }

  @Test
  fun aPlanUnavailableOfflineShowsItsMessageWithoutTheBanner() {
    show(ItineraryUiState.Unavailable, isOffline = true)

    composeRule.onNodeWithText("The itinerary is unavailable offline.").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.itinerary_offline_banner).assertDoesNotExist()
  }

  @Test
  @Config(qualifiers = "en-rUS-w640dp-h320dp")
  fun theOfflineBannerAndEveryRowAreReachableInLandscape() {
    val many =
        (0 until 8).map {
          ItineraryActivity("a$it", "Stop $it", place("Lisbon"), LocalTime.of(8 + it, 0))
        }
    show(ready(many), isOffline = true)

    composeRule.onNodeWithTag(C.Tag.itinerary_offline_banner).assertIsDisplayed()
    composeRule
        .onNodeWithTag(C.Tag.itinerary_list)
        .performScrollToNode(hasTestTag(C.Tag.itineraryActivity("a7")))
    composeRule.onNodeWithText("Stop 7").assertIsDisplayed()
  }

  private companion object {
    const val DISMISS_FAILED = "Couldn't dismiss this. Try again."
  }
}
