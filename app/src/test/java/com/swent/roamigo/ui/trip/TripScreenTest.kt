// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip

import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.model.sync.TripSentWork
import com.swent.roamigo.model.sync.TripSyncState
import com.swent.roamigo.model.sync.sentEdits
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.theme.RoamigoTheme
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
class TripScreenTest {
  @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()
  private var selectedTab by mutableStateOf(TripSection.Detail)
  private var syncState by mutableStateOf<TripSyncState?>(TripSyncState.Synced)
  private var today by mutableStateOf(LocalDate.of(2026, 11, 5))
  private val zone = ZoneId.systemDefault()
  private var lastConfirmedAt by mutableStateOf<Instant?>(null)
  private var sentConfirmation by mutableStateOf<TripSentWork?>(null)
  private var confirmationsShown = 0
  private var primaryClicks = 0
  private var tripsClicks = 0
  private var pauseClicks = 0
  private var membersClicks = 0
  private var addClicks = 0

  private fun show(
      isSharing: Boolean = false,
      name: String = "Lisbon & Porto",
      memberCount: Int = 2,
      withAddButton: Boolean = false,
      withoutTrip: Boolean = false,
  ) {
    val date = LocalDate.of(2026, 11, 5)
    composeRule.setContent {
      RoamigoTheme {
        TripScreen(
            trip =
                if (withoutTrip) null
                else TripHeaderUiState(name, date, date.plusDays(3), memberCount),
            selectedTab = selectedTab,
            isSharing = isSharing,
            syncState = syncState,
            lastConfirmedAt = lastConfirmedAt,
            today = today,
            zone = zone,
            onBack = {},
            onTabSelected = { selectedTab = it },
            onPauseSharing = { pauseClicks++ },
            onMembersClick = { membersClicks++ },
            onTripsClick = { tripsClicks++ },
            onMapClick = {},
            onFriendsClick = {},
            onAddClick = if (withAddButton) ({ addClicks++ }) else null,
            sentConfirmation = sentConfirmation,
            onConfirmationShown = {
              confirmationsShown++
              sentConfirmation = null
            },
        ) {
          Button(onClick = { primaryClicks++ }) { Text("Primary action") }
        }
      }
    }
  }

  @Test
  fun showsSyncedButHidesTheTimeUntilAPlanHasBeenConfirmed() {
    show()

    composeRule.onNodeWithText("Synced").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_sync_last).assertDoesNotExist()
  }

  @Test
  fun sameDaySyncShowsTheTimeWithoutTheDate() {
    val context = composeRule.activity
    Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
    val today = LocalDate.of(2026, 11, 5)
    lastConfirmedAt = today.atTime(LocalTime.of(9, 15)).atZone(zone).toInstant()
    this.today = today
    show()

    composeRule.onNodeWithText("Last: 09:15").assertIsDisplayed()
    composeRule.onNodeWithContentDescription("Trip plan last updated at 09:15").assertIsDisplayed()
  }

  @Test
  @Config(qualifiers = "en-rUS-w320dp-h480dp", fontScale = 1.5f)
  fun offlineStatusAndOlderTimeStayVisibleAcrossTabsOnANarrowScreen() {
    val context = composeRule.activity
    Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
    val today = LocalDate.of(2026, 11, 5)
    val earlier = today.minusDays(1).atTime(LocalTime.of(17, 5)).atZone(zone).toInstant()
    val date = DateFormat.getMediumDateFormat(context).format(Date.from(earlier))
    this.today = today
    show()
    composeRule.runOnIdle {
      syncState = TripSyncState.Offline(0)
      lastConfirmedAt = earlier
    }

    TripSection.entries.forEach { section ->
      composeRule.runOnIdle { selectedTab = section }
      composeRule.onNodeWithText("Offline").assertIsDisplayed()
      composeRule.onNodeWithText("Last: $date, 17:05").assertIsDisplayed()
      composeRule
          .onNodeWithContentDescription("Trip plan last updated at $date, 17:05")
          .assertIsDisplayed()
      composeRule.onNodeWithText("Primary action").assertIsDisplayed()
    }
  }

  @Test
  fun connectivityChipWaitsForTheFirstValueAndAnnouncesChanges() {
    show()

    composeRule
        .onNodeWithTag(C.Tag.trip_sync_status)
        .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

    composeRule.runOnIdle { syncState = null }
    composeRule.onNodeWithTag(C.Tag.trip_sync_status).assertDoesNotExist()

    composeRule.runOnIdle { syncState = TripSyncState.Offline(0) }
    composeRule.onNodeWithText("Offline").assertIsDisplayed()
    composeRule
        .onNodeWithTag(C.Tag.trip_sync_status)
        .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
  }

  @Test
  fun confirmationSaysWhatWasSentOnceThenReportsItShown() {
    show()

    composeRule.runOnIdle { sentConfirmation = TripSentWork(photos = 1) }
    composeRule.onNodeWithText("Back online · sent 1 photo").assertIsDisplayed()
    composeRule.onNodeWithContentDescription("Dismiss").performClick()

    composeRule.onNodeWithText("Back online · sent 1 photo").assertDoesNotExist()
    composeRule.runOnIdle { assertEquals(1, confirmationsShown) }
    composeRule.runOnIdle { sentConfirmation = sentEdits("edit") }
    composeRule.onNodeWithText("Back online · sent 1 plan change").assertIsDisplayed()
  }

  @Test
  fun nothingSentShowsNoConfirmation() {
    sentConfirmation = TripSentWork()
    show()

    composeRule.onNodeWithText("Back online", substring = true).assertDoesNotExist()
  }

  @Test
  fun chipCountsWaitingWorkOfflineThenShowsSyncingAndSynced() {
    syncState = TripSyncState.Offline(3)
    show()

    composeRule.onNodeWithText("Offline · 3 waiting").assertIsDisplayed()
    composeRule
        .onNodeWithContentDescription("Offline, 3 changes or photos waiting to be sent")
        .assertIsDisplayed()

    composeRule.runOnIdle { syncState = TripSyncState.Offline(1) }
    composeRule
        .onNodeWithContentDescription("Offline, 1 change or photo waiting to be sent")
        .assertIsDisplayed()

    composeRule.runOnIdle { syncState = TripSyncState.Syncing }
    composeRule.onNodeWithText("Syncing…").assertIsDisplayed()
    composeRule
        .onNodeWithTag(C.Tag.trip_sync_status)
        .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

    composeRule.runOnIdle { syncState = TripSyncState.Synced }
    composeRule.onNodeWithText("Synced").assertIsDisplayed()
    composeRule.onNodeWithContentDescription("Synced").assertIsDisplayed()
  }

  @Test
  fun syncChipLabelsEachStateForScreenReaders() {
    syncState = TripSyncState.Offline(0)
    show()
    assertChip(text = "Offline", description = "Offline")

    composeRule.runOnIdle { syncState = TripSyncState.Offline(1) }
    assertChip(
        text = "Offline · 1 waiting",
        description = "Offline, 1 change or photo waiting to be sent",
    )

    composeRule.runOnIdle { syncState = TripSyncState.Offline(2) }
    assertChip(
        text = "Offline · 2 waiting",
        description = "Offline, 2 changes or photos waiting to be sent",
    )

    composeRule.runOnIdle { syncState = TripSyncState.Syncing }
    assertChip(text = "Syncing…", description = "Syncing…")

    composeRule.runOnIdle { syncState = TripSyncState.NotSent(1) }
    assertChip(
        text = "1 not sent",
        description = "1 change or photo could not be sent, it will be tried again later",
    )

    composeRule.runOnIdle { syncState = TripSyncState.NotSent(3) }
    assertChip(
        text = "3 not sent",
        description = "3 changes or photos could not be sent, they will be tried again later",
    )

    composeRule.runOnIdle { syncState = TripSyncState.Synced }
    assertChip(text = "Synced", description = "Synced")
  }

  private fun assertChip(text: String, description: String) {
    composeRule
        .onNodeWithTag(C.Tag.trip_sync_status)
        .assertIsDisplayed()
        .assertTextEquals(text)
        .assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.ContentDescription,
                listOf(description),
            )
        )
  }

  @Test
  @Config(qualifiers = "en-rUS-w480dp-h320dp-land", fontScale = 1.5f)
  fun waitingCountStaysVisibleInLandscapeOnASmallDisplay() {
    syncState = TripSyncState.Offline(12)
    show(withAddButton = true)

    composeRule.onNodeWithText("Offline · 12 waiting").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_add_button).assertIsDisplayed()
    composeRule.onNodeWithText("Primary action").assertIsDisplayed()
  }

  @Test
  fun syncDateUsesTheInjectedDayWhenItChanges() {
    Settings.System.putString(
        composeRule.activity.contentResolver,
        Settings.System.TIME_12_24,
        "24",
    )
    val firstDay = LocalDate.of(2026, 11, 5)
    val refreshedAt = firstDay.atTime(LocalTime.of(9, 15)).atZone(zone).toInstant()
    lastConfirmedAt = refreshedAt
    today = firstDay
    show()

    composeRule.onNodeWithText("Last: 09:15").assertIsDisplayed()

    val date = DateFormat.getMediumDateFormat(composeRule.activity).format(Date.from(refreshedAt))
    composeRule.runOnIdle { today = firstDay.plusDays(1) }
    composeRule.onNodeWithText("Last: $date, 09:15").assertIsDisplayed()
  }

  @Test
  @Config(qualifiers = "w320dp-h480dp")
  fun tripTabsAndPrimaryActionsStayReachableOnSmallDisplays() {
    show()

    composeRule.onNodeWithText("Photos").assertIsDisplayed().performClick().assertIsSelected()
    composeRule.onNodeWithText("Primary action").assertIsDisplayed().performClick()
    composeRule.onNodeWithTag(C.Tag.trips_navigation_trips).assertIsDisplayed().performClick()

    composeRule.runOnIdle {
      assertEquals(TripSection.Photos, selectedTab)
      assertEquals(1, primaryClicks)
      assertEquals(1, tripsClicks)
    }
  }

  @Test
  @Config(qualifiers = "w320dp-h480dp", fontScale = 1.5f)
  fun longNameManyMembersAndPauseSharingKeepTheHeaderUsableAtALargeFontScale() {
    show(
        isSharing = true,
        name = "A very long trip name across Portugal, Spain and the south of France",
        memberCount = 8,
        withAddButton = true,
    )

    composeRule.onNodeWithTag(C.Tag.trip_add_button).assertIsDisplayed().performClick()
    composeRule.onNodeWithText("Pause sharing").assertIsDisplayed().performClick()
    composeRule.onNodeWithText("Primary action").assertIsDisplayed().performClick()
    composeRule.onNodeWithContentDescription("Members").assertIsDisplayed()
    composeRule.onNodeWithText("Photos").assertIsDisplayed().performClick().assertIsSelected()

    composeRule.runOnIdle {
      assertEquals(1, addClicks)
      assertEquals(1, pauseClicks)
      assertEquals(1, primaryClicks)
      assertEquals(TripSection.Photos, selectedTab)
    }
  }

  @Test
  fun headerStaysTheSameOnEveryTab() {
    show()

    TripSection.entries.forEach { section ->
      composeRule.runOnIdle { selectedTab = section }
      composeRule.onNodeWithText("Lisbon & Porto").assertIsDisplayed()
      composeRule.onNodeWithText("Thu 5 Nov – Sun 8 Nov").assertIsDisplayed()
      composeRule.onNodeWithContentDescription("Members").assertIsDisplayed()
    }
  }

  @Test
  fun theMemberAvatarsOpenTheMemberList() {
    show()

    composeRule.onNodeWithContentDescription("Members").performClick()

    composeRule.runOnIdle { assertEquals(1, membersClicks) }
  }

  @Test
  @Config(qualifiers = "w640dp-h360dp-land")
  fun landscapeKeepsPauseSharingAndThePrimaryActionReachable() {
    selectedTab = TripSection.Votes
    lastConfirmedAt = Instant.EPOCH
    show(isSharing = true)

    composeRule.onNodeWithText("Synced").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.trip_sync_last).assertIsDisplayed()
    composeRule.onNodeWithText("Pause sharing").assertIsDisplayed().performClick()
    composeRule.onNodeWithText("Primary action").assertIsDisplayed().performClick()
    composeRule.onNodeWithTag(C.Tag.trips_navigation_trips).assertIsDisplayed()

    composeRule.runOnIdle {
      assertEquals(1, pauseClicks)
      assertEquals(1, primaryClicks)
    }
  }

  @Test
  @Config(qualifiers = "w640dp-h360dp-land")
  fun landscapeWithoutLoadedTripStillShowsSyncStatus() {
    show(withoutTrip = true)

    composeRule.onNodeWithText("Synced").assertIsDisplayed()
  }

  @Test
  fun tripsTabStaysHighlightedInsideATrip() {
    show()

    composeRule.onNodeWithTag(C.Tag.trips_navigation_trips).assertIsSelected()
  }
}
