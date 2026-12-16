// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.activity

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.swent.roamigo.R
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.connectivity.ConnectivityRepository
import com.swent.roamigo.model.place.FakePlaceRepository
import com.swent.roamigo.model.place.PlaceCandidate
import com.swent.roamigo.model.place.londonProximity
import com.swent.roamigo.model.trip.Activity
import com.swent.roamigo.model.trip.FakeTripRepository
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.activity.ActivityDraft
import com.swent.roamigo.model.trip.activity.ActivityRepository
import com.swent.roamigo.model.trip.activity.FakeActivityRepository
import com.swent.roamigo.ui.components.NotImplemented
import com.swent.roamigo.ui.navigationTestTrip
import com.swent.roamigo.ui.placepicker.PlacePickerTestTags
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.TRIP_ID
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.day
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.place
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.storedActivity
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.trip
import java.time.LocalTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w390dp-h844dp")
class ActivityFormRouteTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val candidate = PlaceCandidate("market", "Time Out Market", "Lisbon", "Provider")
  private val places = FakePlaceRepository(search = { _, _ -> listOf(candidate) })
  private val activities = FakeActivityRepository()
  private var tripRepository: TripRepository = FakeTripRepository()
  private var closed = 0
  private val saved = mutableListOf<String>()

  private fun show(
      mode: ActivityFormMode = ActivityFormMode.Create(TRIP_ID, day),
      modifier: Modifier = Modifier,
      viewModelFactory: ViewModelProvider.Factory? = null,
      repository: ActivityRepository = activities,
      lifecycleOwner: LifecycleOwner? = null,
      onDelete: () -> (() -> Unit)? = { null },
      restoration: StateRestorationTester? = null,
      connectivity: ConnectivityRepository? = null,
  ) {
    val content: @Composable () -> Unit = {
      CompositionLocalProvider(
          LocalLifecycleOwner provides (lifecycleOwner ?: LocalLifecycleOwner.current)
      ) {
        RoamigoTheme {
          ActivityFormRoute(
              activityRepository = repository,
              placeRepository = places,
              mode = mode,
              trip = trip,
              onClose = { closed++ },
              onActivitySaved = { saved += it },
              modifier = modifier,
              tripRepository = tripRepository,
              viewModelFactory = viewModelFactory,
              onDelete = onDelete(),
              connectivityRepository = connectivity,
          )
        }
      }
    }
    if (restoration == null) compose.setContent(content) else restoration.setContent(content)
  }

  /** A form filled through the injected factory, so the test starts from a valid draft. */
  private fun filledCreateForm(repository: ActivityRepository): ActivityFormViewModel =
      ActivityFormViewModel(
              repository,
              tripRepository,
              ActivityFormMode.Create(TRIP_ID, day),
              trip,
              SavedStateHandle(),
          )
          .apply {
            updateName("Dinner")
            updateTime(LocalTime.NOON)
            updatePlace(place)
          }

  private fun formWithSaveGate(
      gate: CompletableDeferred<Unit>,
      mode: ActivityFormMode = ActivityFormMode.Create(TRIP_ID, day),
  ): ActivityFormViewModel {
    val stored =
        if (mode is ActivityFormMode.Edit) FakeActivityRepository(listOf(mode.activity))
        else activities
    val gated =
        object : ActivityRepository by stored {
          override suspend fun createActivity(
              tripId: String,
              activityId: String,
              draft: ActivityDraft,
          ): Activity {
            gate.await()
            return stored.createActivity(tripId, activityId, draft)
          }

          override suspend fun updateActivity(
              tripId: String,
              activityId: String,
              draft: ActivityDraft,
              original: ActivityDraft?,
              operationId: String?,
          ): Activity {
            gate.await()
            return stored.updateActivity(tripId, activityId, draft, original, operationId)
          }
        }
    return if (mode is ActivityFormMode.Edit) {
      ActivityFormViewModel(gated, tripRepository, mode, trip, SavedStateHandle()).apply {
        updateName("Updated activity")
      }
    } else {
      filledCreateForm(gated)
    }
  }

  private fun ActivityFormViewModel.factory() = viewModelFactory { initializer { this@factory } }

  @Test
  fun offlinePlacePickerUsesTheTripDestinations() {
    tripRepository =
        FakeTripRepository(
            trips = listOf(navigationTestTrip(TRIP_ID, "Trip").copy(destinations = listOf(place)))
        )
    show(
        connectivity =
            object : ConnectivityRepository {
              override val isOnline = flowOf(false)
            }
    )

    compose.onNodeWithTag(ActivityFormTestTags.PLACE).performClick()
    compose.onNodeWithTag(PlacePickerTestTags.QUERY).assertDoesNotExist()
    compose.onNodeWithTag(ActivityFormTestTags.SAVED_PLACES_DIALOG).assertIsDisplayed()
    compose.onNodeWithTag(ActivityFormTestTags.savedPlace(0)).performClick()
    compose.onNodeWithTag(ActivityFormTestTags.SCREEN).assertIsDisplayed()
    // The empty name also takes the place's name, so the place field is what is checked.
    compose
        .onNodeWithTag(ActivityFormTestTags.PLACE)
        .assertTextContains(place.name, substring = true)
    compose.onNodeWithTag(ActivityFormTestTags.NAME).assertTextContains(place.name)
  }

  @Test
  fun offlinePlacePickerExplainsWhenTripPlacesCannotBeLoaded() {
    tripRepository = FakeTripRepository(failure = IllegalStateException("Trip unavailable"))
    show(
        connectivity =
            object : ConnectivityRepository {
              override val isOnline = flowOf(false)
            }
    )

    compose.onNodeWithTag(ActivityFormTestTags.PLACE).performClick()
    compose.onNodeWithText("No trip places are available offline.").assertIsDisplayed()
    compose.onNodeWithText("Cancel").performClick()
    compose.onNodeWithTag(ActivityFormTestTags.SCREEN).assertIsDisplayed()
  }

  @Test
  fun editingKeepsTheExistingPlacePickerWhenConnectivityIsLost() {
    show(
        mode = ActivityFormMode.Edit(TRIP_ID, storedActivity()),
        connectivity =
            object : ConnectivityRepository {
              override val isOnline = flowOf(false)
            },
    )

    compose.onNodeWithTag(ActivityFormTestTags.PLACE).performClick()
    compose.onNodeWithTag(PlacePickerTestTags.QUERY).assertIsDisplayed()
  }

  private fun pressBack() {
    compose.waitForIdle()
    compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
  }

  @Test
  fun closingAnUnchangedFormLeavesWithoutAsking() {
    show()
    compose.onNodeWithTag(ActivityFormTestTags.CLOSE).performClick()
    compose.runOnIdle { assertEquals(1, closed) }
    compose.onNodeWithText("Discard your changes?").assertDoesNotExist()
  }

  @Test
  fun closingAChangedFormAsksFirst() {
    show()
    compose.onNodeWithTag(ActivityFormTestTags.NAME).performTextInput("Dinner")
    compose.onNodeWithTag(ActivityFormTestTags.CLOSE).performClick()
    compose.onNodeWithText("Discard your changes?").assertIsDisplayed()
    compose.onNodeWithText("Keep editing").performClick()
    compose.onNodeWithText("Discard your changes?").assertDoesNotExist()
    compose.onNodeWithText("Dinner").assertExists()
    compose.runOnIdle { assertEquals(0, closed) }

    compose.onNodeWithTag(ActivityFormTestTags.CLOSE).performClick()
    compose.onNodeWithTag(ActivityFormTestTags.DISCARD_CONFIRM).performClick()
    compose.runOnIdle { assertEquals(1, closed) }
  }

  @Test
  fun backOnAChangedFormAsksFirst() {
    show()
    compose.onNodeWithTag(ActivityFormTestTags.NAME).performTextInput("Dinner")
    pressBack()
    compose.onNodeWithText("Discard your changes?").assertIsDisplayed()
    compose.runOnIdle { assertEquals(0, closed) }
  }

  @Test
  fun thePlaceSearchIsLimitedToTheAreaOfTheTrip() {
    tripRepository =
        FakeTripRepository(
            trips =
                listOf(
                    navigationTestTrip(TRIP_ID, "London")
                        .copy(
                            destinations =
                                listOf(
                                    TripLocation(
                                        londonProximity.latitude,
                                        londonProximity.longitude,
                                        "London",
                                        "GB",
                                    )
                                )
                        )
                )
        )
    show()

    compose.pickPlace(candidate)

    compose.runOnIdle {
      assertEquals(londonProximity, places.searchRequests.last().proximity)
      assertEquals(setOf("GB"), places.searchRequests.last().countryCodes)
    }
  }

  @Test
  fun thePlacePickerWaitsForTheTripsDestinationsAndBackReturnsToTheForm() {
    val neverLoads = CompletableDeferred<Trip?>()
    tripRepository =
        object : TripRepository by FakeTripRepository() {
          override suspend fun getTrip(tripId: String): Trip? = neverLoads.await()
        }
    show()

    compose.onNodeWithTag(ActivityFormTestTags.PLACE).performClick()

    // The picker reads its area once, so it must not open before the area is known.
    compose
        .onNodeWithContentDescription("Looking up the trip's destination", substring = true)
        .assertIsDisplayed()
    compose.onNodeWithTag(PlacePickerTestTags.QUERY).assertDoesNotExist()
    pressBack()
    compose.onNodeWithTag(ActivityFormTestTags.SCREEN).assertIsDisplayed()
  }

  @Test
  fun withoutAnAreaThePlaceSearchHasNoLocationAndNoCountry() {
    show()

    compose.pickPlace(candidate)

    compose.runOnIdle {
      assertEquals(null, places.searchRequests.last().proximity)
      assertEquals(emptySet<String>(), places.searchRequests.last().countryCodes)
    }
  }

  @Test
  fun theActivityNameIsOfferedInThePlacePickerWithoutBeingSearched() {
    show()
    compose.onNodeWithTag(ActivityFormTestTags.NAME).performTextInput("Louvre Museum")

    compose.onNodeWithTag(ActivityFormTestTags.PLACE).performClick()
    compose.waitForTag(PlacePickerTestTags.QUERY)

    // The name is only offered as text: nothing is sent to the provider until the user searches.
    compose.onNodeWithTag(PlacePickerTestTags.QUERY).assertTextContains("Louvre Museum")
    compose.runOnIdle { assertEquals(emptyList<Any>(), places.searchRequests) }
  }

  @Test
  fun anEmptyActivityNameLeavesThePlaceSearchBlank() {
    show()

    compose.onNodeWithTag(ActivityFormTestTags.PLACE).performClick()
    compose.waitForTag(PlacePickerTestTags.QUERY)

    compose.runOnIdle { assertEquals(emptyList<Any>(), places.searchRequests) }
  }

  @Test
  fun cancellingThePlacePickerKeepsTheForm() {
    show()
    compose.onNodeWithTag(ActivityFormTestTags.NAME).performTextInput("Dinner")
    compose.onNodeWithTag(ActivityFormTestTags.PLACE).performClick()
    compose.onNodeWithTag(PlacePickerTestTags.QUERY).assertIsDisplayed()
    compose.onNodeWithTag(ActivityFormTestTags.SCREEN).assertDoesNotExist()
    compose.onNodeWithTag(PlacePickerTestTags.CANCEL).performClick()
    compose.onNodeWithTag(ActivityFormTestTags.SCREEN).assertIsDisplayed()
    compose.onNodeWithText("Dinner").assertExists()
    compose.onNodeWithText("Choose a place").assertExists()
    compose.runOnIdle { assertEquals(0, closed) }
  }

  @Test
  fun missingFieldsAreReportedAndNothingIsSaved() {
    show()
    compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).performClick()
    compose.onNodeWithText("Enter a name for the activity.").assertIsDisplayed()
    compose.onNodeWithText("Choose a place for the activity.").performScrollTo().assertIsDisplayed()
    compose
        .onNodeWithText("Choose when this activity starts.")
        .performScrollTo()
        .assertIsDisplayed()
    compose.runOnIdle {
      assertTrue(saved.isEmpty())
      assertTrue(runBlocking { activities.observeActivities(TRIP_ID).first() }.isEmpty())
    }
  }

  @Test
  fun filledFormIsSavedThroughTheRepositoryAndReportedOnce() {
    show()
    compose.onNodeWithTag(ActivityFormTestTags.NAME).performTextInput("Dinner")
    compose.pickNoon()
    compose.pickPlace(candidate)
    compose.onNodeWithText("Time Out Market").assertExists()
    compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).performClick()
    compose.waitUntil(5_000) { saved.isNotEmpty() }
    compose.runOnIdle {
      val stored = runBlocking { activities.observeActivities(TRIP_ID).first() }.single()
      assertEquals(listOf(stored.uid), saved)
      assertEquals("Dinner", stored.name)
      assertEquals("Time Out Market", stored.location.name)
    }
  }

  @Test
  fun editModeSavesTheChangesButDoesNotPretendToDelete() {
    val activity = storedActivity()
    val stored = FakeActivityRepository(listOf(activity))
    show(ActivityFormMode.Edit(TRIP_ID, activity), repository = stored)
    compose
        .onNodeWithTag(ActivityFormTestTags.DELETE)
        .assert(SemanticsMatcher.expectValue(NotImplemented, true))
        .performScrollTo()
        .performClick()
    compose.runOnIdle { assertEquals("Not implemented yet", ShadowToast.getTextOfLatestToast()) }
    ShadowToast.reset()

    compose.onNodeWithTag(ActivityFormTestTags.NAME).performTextInput("Late ")
    compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).performClick()
    compose.waitUntil { saved.isNotEmpty() }
    compose.runOnIdle {
      assertNull(ShadowToast.getTextOfLatestToast())
      assertEquals(listOf(activity.uid), saved)
      assertEquals(
          listOf(activity.copy(name = "Late ${activity.name}")),
          runBlocking { stored.observeActivities(TRIP_ID).first() },
      )
    }
  }

  @Test
  fun deletingAsksFirstAndKeepingTheActivityDoesNothing() {
    var deletions = 0
    show(ActivityFormMode.Edit(TRIP_ID, storedActivity()), onDelete = { { deletions++ } })

    compose.onNodeWithTag(ActivityFormTestTags.DELETE).performScrollTo().performClick()
    compose.onNodeWithText("Delete this activity?").assertIsDisplayed()
    compose.onNodeWithText("Keep").performClick()
    compose.runOnIdle { assertEquals(0, deletions) }

    compose.onNodeWithTag(ActivityFormTestTags.DELETE).performScrollTo().performClick()
    compose.onNodeWithTag(ActivityFormTestTags.DELETE_CONFIRM).performClick()
    compose.runOnIdle {
      assertEquals(1, deletions)
      assertNull(ShadowToast.getTextOfLatestToast())
    }
    compose.onNodeWithText("Delete this activity?").assertDoesNotExist()
  }

  @Test
  fun deletionConfirmationDismissesWhenTheCallerWithdrawsTheAction() {
    var deletions = 0
    val deletion = mutableStateOf<(() -> Unit)?>({ deletions++ })
    show(ActivityFormMode.Edit(TRIP_ID, storedActivity()), onDelete = { deletion.value })

    compose.onNodeWithTag(ActivityFormTestTags.DELETE).performScrollTo().performClick()
    val confirm = compose.onNodeWithTag(ActivityFormTestTags.DELETE_CONFIRM)
    confirm.assertIsDisplayed()
    val queuedConfirm = confirm.queuedClickAction()
    compose.runOnIdle { deletion.value = null }

    confirm.assertDoesNotExist()
    compose.runOnIdle { queuedConfirm() }
    compose.runOnIdle { assertEquals(0, deletions) }
    compose.onNodeWithTag(ActivityFormTestTags.PLACE).performClick()
    compose.onNodeWithTag(PlacePickerTestTags.QUERY).assertIsDisplayed()
    compose.onNodeWithTag(PlacePickerTestTags.CANCEL).performClick()

    compose.runOnIdle { deletion.value = { deletions++ } }
    compose.onNodeWithTag(ActivityFormTestTags.DELETE_CONFIRM).assertDoesNotExist()
    compose.runOnIdle { assertEquals(0, deletions) }

    openDeleteConfirmation()
    compose.runOnIdle {
      queuedConfirm()
      assertEquals(0, deletions)
      assertEquals(0, closed)
    }
    confirm.assertIsDisplayed()
    confirm.performClick()
    confirm.assertDoesNotExist()
    compose.runOnIdle { assertEquals(1, deletions) }
  }

  @Test
  fun queuedDeleteCannotOpenConfirmationAfterTheActionIsWithdrawn() {
    var deletions = 0
    val deletion = mutableStateOf<(() -> Unit)?>({ deletions++ })
    show(ActivityFormMode.Edit(TRIP_ID, storedActivity()), onDelete = { deletion.value })
    val queuedDelete = compose.onNodeWithTag(ActivityFormTestTags.DELETE).queuedClickAction()

    compose.runOnIdle { deletion.value = null }
    compose
        .onNodeWithTag(ActivityFormTestTags.DELETE)
        .assert(SemanticsMatcher.expectValue(NotImplemented, true))
    compose.runOnIdle {
      queuedDelete()
      // Restore the action before recomposition can dismiss a wrongly opened confirmation.
      deletion.value = { deletions++ }
    }

    compose.onNodeWithTag(ActivityFormTestTags.DELETE_CONFIRM).assertDoesNotExist()
    compose.runOnIdle { assertEquals(0, deletions) }
  }

  @Test
  fun queuedDeletionConfirmationUsesTheLatestActionOnlyOnce() {
    var originalDeletions = 0
    var updatedDeletions = 0
    val deletion = mutableStateOf<() -> Unit>({ originalDeletions++ })
    show(ActivityFormMode.Edit(TRIP_ID, storedActivity()), onDelete = { deletion.value })
    openDeleteConfirmation()
    val confirm = compose.onNodeWithTag(ActivityFormTestTags.DELETE_CONFIRM)
    val queuedConfirm = confirm.queuedClickAction()

    compose.runOnIdle { deletion.value = { updatedDeletions++ } }
    confirm.assertIsDisplayed()
    compose.runOnIdle {
      queuedConfirm()
      queuedConfirm()
      assertEquals(0, originalDeletions)
      assertEquals(1, updatedDeletions)
    }
    confirm.assertDoesNotExist()
  }

  @Test
  fun queuedDeleteCannotOpenConfirmationDuringAnActivitySave() {
    verifyQueuedDeletionActionDuringSave(confirmAlreadyOpen = false)
  }

  @Test
  fun queuedDeletionConfirmationCannotDeleteDuringAnActivitySave() {
    verifyQueuedDeletionActionDuringSave(confirmAlreadyOpen = true)
  }

  private fun verifyQueuedDeletionActionDuringSave(confirmAlreadyOpen: Boolean) {
    val gate = CompletableDeferred<Unit>()
    val mode = ActivityFormMode.Edit(TRIP_ID, storedActivity())
    val form = formWithSaveGate(gate, mode)
    var deletions = 0
    show(mode, viewModelFactory = form.factory(), onDelete = { { deletions++ } })
    if (confirmAlreadyOpen) openDeleteConfirmation()
    val tag =
        if (confirmAlreadyOpen) ActivityFormTestTags.DELETE_CONFIRM else ActivityFormTestTags.DELETE
    val queuedAction = compose.onNodeWithTag(tag).queuedClickAction()

    // Both actions run before Compose can reflect the ViewModel's SAVING state.
    compose.runOnIdle {
      form.save()
      assertTrue(form.uiState.value.isSaving)
      queuedAction()
    }

    compose.onNodeWithTag(ActivityFormTestTags.DELETE_CONFIRM).assertDoesNotExist()
    compose.runOnIdle {
      assertEquals(0, deletions)
      assertTrue(saved.isEmpty())
    }
    gate.complete(Unit)
    compose.waitUntil { saved.isNotEmpty() }
    compose.runOnIdle {
      assertEquals(listOf(mode.activity.uid), saved)
      assertEquals(0, deletions)
      assertEquals(0, closed)
    }
  }

  @Test
  fun queuedDeleteAndDiscardActionsKeepTheFirstConfirmation() {
    var deletions = 0
    show(ActivityFormMode.Edit(TRIP_ID, storedActivity()), onDelete = { { deletions++ } })
    compose.onNodeWithTag(ActivityFormTestTags.NAME).performTextInput("Updated ")
    val delete = compose.onNodeWithTag(ActivityFormTestTags.DELETE).queuedClickAction()
    val close = compose.onNodeWithTag(ActivityFormTestTags.CLOSE).queuedClickAction()
    val deleteConfirm = compose.onNodeWithTag(ActivityFormTestTags.DELETE_CONFIRM)
    val discardConfirm = compose.onNodeWithTag(ActivityFormTestTags.DISCARD_CONFIRM)

    compose.runOnIdle {
      delete()
      close()
    }
    deleteConfirm.assertIsDisplayed()
    discardConfirm.assertDoesNotExist()
    val staleDeleteConfirm = deleteConfirm.queuedClickAction()
    val keep = compose.onNodeWithText("Keep")
    val staleDeleteDismiss = keep.queuedClickAction()
    keep.performClick()
    deleteConfirm.assertDoesNotExist()
    compose.onNodeWithTag(ActivityFormTestTags.SCREEN).assertIsDisplayed()

    compose.runOnIdle {
      close()
      delete()
      staleDeleteConfirm()
      staleDeleteDismiss()
    }
    discardConfirm.assertIsDisplayed()
    deleteConfirm.assertDoesNotExist()
    val staleDiscardConfirm = discardConfirm.queuedClickAction()
    val keepEditing = compose.onNodeWithText("Keep editing")
    val staleDiscardDismiss = keepEditing.queuedClickAction()
    keepEditing.performClick()
    discardConfirm.assertDoesNotExist()

    openDeleteConfirmation()
    compose.runOnIdle {
      staleDiscardConfirm()
      staleDiscardDismiss()
      staleDeleteConfirm()
      staleDeleteDismiss()
    }
    deleteConfirm.assertIsDisplayed()
    compose.onNodeWithText("Keep").performClick()

    deleteConfirm.assertDoesNotExist()
    compose.onNodeWithTag(ActivityFormTestTags.NAME).assertTextContains("Updated", substring = true)
    compose.runOnIdle {
      assertEquals(0, deletions)
      assertEquals(0, closed)
    }
  }

  @Test
  fun queuedPickerAndDeleteActionsKeepTheFirstOverlay() {
    var deletions = 0
    show(ActivityFormMode.Edit(TRIP_ID, storedActivity()), onDelete = { { deletions++ } })
    val delete = compose.onNodeWithTag(ActivityFormTestTags.DELETE).queuedClickAction()
    val openPicker = compose.onNodeWithTag(ActivityFormTestTags.PLACE).queuedClickAction()
    val query = compose.onNodeWithTag(PlacePickerTestTags.QUERY)
    val confirm = compose.onNodeWithTag(ActivityFormTestTags.DELETE_CONFIRM)

    compose.runOnIdle {
      openPicker()
      delete()
    }
    query.assertIsDisplayed()
    confirm.assertDoesNotExist()
    val cancel = compose.onNodeWithTag(PlacePickerTestTags.CANCEL)
    val stalePickerCancel = cancel.queuedClickAction()
    cancel.performClick()
    query.assertDoesNotExist()
    confirm.assertDoesNotExist()
    compose.onNodeWithTag(ActivityFormTestTags.SCREEN).assertIsDisplayed()

    compose.runOnIdle {
      delete()
      openPicker()
      stalePickerCancel()
    }
    confirm.assertIsDisplayed()
    query.assertDoesNotExist()
    compose.onNodeWithText("Keep").performClick()

    confirm.assertDoesNotExist()
    query.assertDoesNotExist()
    compose.onNodeWithTag(ActivityFormTestTags.SCREEN).assertIsDisplayed()
    compose.runOnIdle {
      assertEquals(0, deletions)
      assertEquals(0, closed)
    }
  }

  private fun openDeleteConfirmation() {
    compose.onNodeWithTag(ActivityFormTestTags.DELETE).performScrollTo().performClick()
  }

  @Test
  fun queuedPickerCallbackCannotOpenDuringAnActivitySave() {
    val gate = CompletableDeferred<Unit>()
    val form = formWithSaveGate(gate)
    show(viewModelFactory = form.factory())
    val openPicker = compose.onNodeWithTag(ActivityFormTestTags.PLACE).clickAction()

    compose.runOnIdle {
      form.save()
      openPicker()
    }

    compose.onNodeWithTag(ActivityFormTestTags.SCREEN).assertIsDisplayed()
    compose.onNodeWithTag(PlacePickerTestTags.CANCEL).assertDoesNotExist()
    assertTrue(form.uiState.value.isSaving)
    gate.complete(Unit)
    compose.waitUntil { saved.isNotEmpty() }
    assertEquals(1, saved.size)
  }

  @Test
  fun discardConfirmationRechecksTheUpdatedClosePolicy() {
    val closeAllowed = mutableStateOf<() -> Boolean>({ true })
    showSharedForm(canClose = { closeAllowed.value })

    compose.onNodeWithText("Close form").performClick()
    val confirm = compose.onNodeWithTag(ActivityFormTestTags.DISCARD_CONFIRM)
    confirm.assertIsDisplayed()
    val confirmDiscard = confirm.clickAction()

    compose.runOnIdle { closeAllowed.value = { false } }
    compose.runOnIdle { confirmDiscard() }

    confirm.assertDoesNotExist()
    compose.runOnIdle { assertEquals(0, closed) }
  }

  @Test
  fun confirmingDiscardUsesTheUpdatedCloseCallback() {
    val close = mutableStateOf<() -> Unit>({ error("Stale close callback") })
    showSharedForm(onClose = { close.value })

    compose.onNodeWithText("Close form").performClick()
    val confirm = compose.onNodeWithTag(ActivityFormTestTags.DISCARD_CONFIRM)
    confirm.assertIsDisplayed()
    val confirmDiscard = confirm.clickAction()

    compose.runOnIdle { close.value = { closed++ } }
    compose.runOnIdle { confirmDiscard() }

    confirm.assertDoesNotExist()
    compose.runOnIdle { assertEquals(1, closed) }
  }

  @Test
  fun obsoleteDiscardActionsCannotAffectAReopenedConfirmation() {
    showSharedForm()
    val close = compose.onNodeWithText("Close form")
    val confirm = compose.onNodeWithTag(ActivityFormTestTags.DISCARD_CONFIRM)
    val keepEditing = compose.onNodeWithText("Keep editing")

    close.performClick()
    val obsoleteConfirm = confirm.queuedClickAction()
    val obsoleteDismiss = keepEditing.queuedClickAction()
    keepEditing.performClick()
    confirm.assertDoesNotExist()

    close.performClick()
    compose.runOnIdle {
      obsoleteConfirm()
      obsoleteDismiss()
      assertEquals(0, closed)
    }
    confirm.assertIsDisplayed()
    confirm.performClick()
    confirm.assertDoesNotExist()
    compose.runOnIdle { assertEquals(1, closed) }
  }

  @Test
  fun obsoletePickerCancellationCannotCloseAReopenedPicker() {
    // Exercise the callback supplied to picker content directly. PlacePickerRoute separately
    // ignores repeated cancellations, so its button would mask a missing shared overlay check.
    showSharedForm(picker = { cancel -> Button(onClick = cancel) { Text("Cancel picker") } })
    val open = compose.onNodeWithText("Open picker")
    val cancel = compose.onNodeWithText("Cancel picker")

    open.performClick()
    val obsoleteCancel = cancel.queuedClickAction()
    cancel.performClick()
    open.assertIsDisplayed()

    open.performClick()
    compose.runOnIdle { obsoleteCancel() }
    cancel.assertIsDisplayed()
    open.assertDoesNotExist()
    cancel.performClick()
    open.assertIsDisplayed()
    cancel.assertDoesNotExist()
    compose.runOnIdle { assertEquals(0, closed) }
  }

  private fun SemanticsNodeInteraction.clickAction(): () -> Boolean =
      checkNotNull(fetchSemanticsNode().config[SemanticsActions.OnClick].action) {
        "Expected the Compose semantics OnClick action to contain a handler"
      }

  /**
   * Captures the button handler for this opening. Compose's semantics action requires an attached
   * node and reads its current handler, so invoking it later would model a different event. The
   * wrapper and its onClick field are Compose implementation details.
   */
  private fun SemanticsNodeInteraction.queuedClickAction(): () -> Unit {
    val action = clickAction()
    val nodeField =
        checkNotNull(
            action.javaClass.declaredFields.singleOrNull {
              Modifier.Node::class.java.isAssignableFrom(it.type)
            }
        ) {
          "Expected a Compose clickable node in the semantics action: ${action.javaClass.name}"
        }
    return try {
      val node = nodeField.apply { isAccessible = true }.get(action)
      val handler = ReflectionHelpers.getField<Any?>(node, "onClick")
      check(handler is Function0<*>) {
        "Expected a Compose onClick handler on ${node.javaClass.name}"
      }
      val click: () -> Unit = { handler() }
      click
    } catch (failure: Exception) {
      throw AssertionError("Could not capture the Compose clickable onClick handler", failure)
    }
  }

  private fun showSharedForm(
      canClose: () -> (() -> Boolean) = { { true } },
      onClose: () -> (() -> Unit) = { { closed++ } },
      picker: @Composable (closePicker: () -> Unit) -> Unit = {
        error("The test only opens discard confirmation")
      },
  ) {
    compose.setContent {
      RoamigoTheme {
        FormRouteContent(
            canOpenPicker = { true },
            canClose = canClose(),
            needsDiscard = { true },
            onClose = onClose(),
            discardMessage = R.string.activity_form_discard_message,
            picker = picker,
        ) { openPicker, close ->
          Column {
            Button(onClick = openPicker) { Text("Open picker") }
            Button(onClick = close) { Text("Close form") }
          }
        }
      }
    }
  }

  @Test
  fun restoredPickerCanCancelBackToTheDraft() {
    val restoration = StateRestorationTester(compose)
    show(restoration = restoration)
    compose.onNodeWithTag(ActivityFormTestTags.NAME).performTextInput("Dinner")
    compose.onNodeWithTag(ActivityFormTestTags.PLACE).performClick()
    val query = compose.onNodeWithTag(PlacePickerTestTags.QUERY)
    query.assertIsDisplayed()

    restoration.emulateSavedInstanceStateRestore()

    query.assertIsDisplayed()
    compose.onNodeWithTag(PlacePickerTestTags.CANCEL).performClick()
    compose.onNodeWithTag(ActivityFormTestTags.NAME).assertTextContains("Dinner")
    compose.runOnIdle { assertEquals(0, closed) }
  }

  @Test
  fun restoredDiscardConfirmationCanKeepEditingTheDraft() {
    val restoration = StateRestorationTester(compose)
    show(restoration = restoration)
    compose.onNodeWithTag(ActivityFormTestTags.NAME).performTextInput("Dinner")
    compose.onNodeWithTag(ActivityFormTestTags.CLOSE).performClick()
    val confirm = compose.onNodeWithTag(ActivityFormTestTags.DISCARD_CONFIRM)
    confirm.assertIsDisplayed()

    restoration.emulateSavedInstanceStateRestore()

    confirm.assertIsDisplayed()
    compose.onNodeWithText("Keep editing").performClick()
    confirm.assertDoesNotExist()
    compose.onNodeWithTag(ActivityFormTestTags.NAME).assertTextContains("Dinner")
    compose.runOnIdle { assertEquals(0, closed) }
  }

  @Test
  fun restoredDeletionConfirmationCanDeleteTheActivityOnce() {
    val restoration = StateRestorationTester(compose)
    var deletions = 0
    show(
        ActivityFormMode.Edit(TRIP_ID, storedActivity()),
        onDelete = { { deletions++ } },
        restoration = restoration,
    )
    openDeleteConfirmation()
    val confirm = compose.onNodeWithTag(ActivityFormTestTags.DELETE_CONFIRM)
    confirm.assertIsDisplayed()

    restoration.emulateSavedInstanceStateRestore()

    confirm.assertIsDisplayed()
    compose.runOnIdle { assertEquals(0, deletions) }
    confirm.performClick()
    confirm.assertDoesNotExist()
    compose.runOnIdle {
      assertEquals(1, deletions)
      assertEquals(0, closed)
    }
  }

  @Test
  fun leavingIsIgnoredWhileSavingAndAllowedWithoutAskingOnceSaved() {
    val gate = CompletableDeferred<Unit>()
    val form = formWithSaveGate(gate)
    show(viewModelFactory = form.factory())

    compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).performClick()
    compose.waitUntil(5_000) { form.uiState.value.isSaving }
    pressBack()
    compose.onNodeWithText("Discard your changes?").assertDoesNotExist()
    compose.runOnIdle { assertEquals(0, closed) }

    gate.complete(Unit)
    compose.waitUntil(5_000) { saved.isNotEmpty() }
    assertTrue(form.uiState.value.isDirty)
    pressBack()
    compose.onNodeWithText("Discard your changes?").assertDoesNotExist()
    compose.runOnIdle { assertEquals(1, closed) }
  }

  @Test
  fun aSaveEndingInTheBackgroundIsReportedOnceTheFormIsResumed() {
    val owner = ManualLifecycleOwner()
    compose.runOnUiThread { owner.registry.currentState = Lifecycle.State.STARTED }
    val form = filledCreateForm(activities)
    show(viewModelFactory = form.factory(), lifecycleOwner = owner)

    form.save()
    compose.waitUntil(5_000) { form.uiState.value.isSaved }
    compose.waitForIdle()
    assertTrue(saved.isEmpty())

    compose.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
    compose.waitUntil(5_000) { saved.isNotEmpty() }
    compose.runOnUiThread {
      owner.registry.currentState = Lifecycle.State.STARTED
      owner.registry.currentState = Lifecycle.State.RESUMED
    }
    compose.runOnIdle {
      val stored = runBlocking { activities.observeActivities(TRIP_ID).first() }.single()
      assertEquals(listOf(stored.uid), saved)
    }
  }

  @Test
  fun anActivityRemovedMeanwhileDisablesSavingAndLeavesWithoutAsking() {
    show(ActivityFormMode.Edit(TRIP_ID, storedActivity()))
    compose.onNodeWithTag(ActivityFormTestTags.NAME).performTextInput("Late ")
    compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).performClick()

    compose.waitUntil(5_000) {
      compose.onAllNodesWithTag(ActivityFormTestTags.FAILURE).fetchSemanticsNodes().isNotEmpty()
    }
    compose
        .onNodeWithTag(ActivityFormTestTags.FAILURE)
        .assertTextContains("removed", substring = true)
    compose.onNodeWithTag(ActivityFormTestTags.SUBMIT).assertIsNotEnabled()
    pressBack()
    compose.onNodeWithText("Discard your changes?").assertDoesNotExist()
    compose.runOnIdle {
      assertEquals(1, closed)
      assertTrue(saved.isEmpty())
    }
  }

  @Test
  fun callerModifierReachesTheFormAndThePlacePicker() {
    show(modifier = Modifier.semantics { contentDescription = HOST })
    compose.onNodeWithContentDescription(HOST).assertExists()
    compose.onNodeWithTag(ActivityFormTestTags.PLACE).performClick()
    compose.onNodeWithTag(PlacePickerTestTags.QUERY).assertIsDisplayed()
    compose.onNodeWithContentDescription(HOST).assertExists()
  }

  @Test
  fun draftSurvivesWhenTheParentRecomposesWithTheSameArguments() {
    var parentTick by mutableIntStateOf(0)
    compose.setContent {
      RoamigoTheme {
        // Reading the tick makes the parent recompose and call the route again.
        Text("tick $parentTick")
        ActivityFormRoute(
            activityRepository = activities,
            tripRepository = tripRepository,
            placeRepository = places,
            // New but equal objects, as a parent rebuilding its arguments would pass.
            mode = ActivityFormMode.Create(TRIP_ID, day),
            trip = trip.copy(),
            onClose = { closed++ },
            onActivitySaved = { saved += it },
        )
      }
    }
    compose.onNodeWithTag(ActivityFormTestTags.NAME).performTextInput("Dinner")
    repeat(2) {
      compose.runOnIdle { parentTick++ }
      compose.onNodeWithText("tick ${it + 1}").assertExists()
    }
    compose.onNodeWithText("Dinner").assertExists()
  }

  private companion object {
    const val HOST = "activity form host"
  }

  /** Lets a test hold the form below RESUMED, as when the app goes to the background. */
  private class ManualLifecycleOwner : LifecycleOwner {
    val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle
      get() = registry
  }
}
