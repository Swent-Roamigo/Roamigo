// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip.suggestion

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.R
import com.swent.roamigo.model.authentication.AuthenticatedUser
import com.swent.roamigo.model.authentication.FakeAuthRepository
import com.swent.roamigo.model.place.FakePlaceRepository
import com.swent.roamigo.model.place.PlaceCandidate
import com.swent.roamigo.model.trip.FakeTripRepository
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.activity.ActivityCreationException
import com.swent.roamigo.model.trip.activity.ActivityDraft
import com.swent.roamigo.model.trip.activity.FakeActivityRepository
import com.swent.roamigo.model.trip.activity.SuggestionVoteRepository
import com.swent.roamigo.model.trip.activity.SuggestionWithVote
import com.swent.roamigo.ui.navigationTestTrip
import com.swent.roamigo.ui.placepicker.PlacePickerTestTags
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.TRIP_ID
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.day
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.place
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures.trip
import com.swent.roamigo.ui.trip.activity.ActivityFormTestTags
import com.swent.roamigo.ui.trip.activity.waitForTag
import java.io.IOException
import java.time.LocalTime
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
class SuggestionFormUiTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private fun openForm(
      repository: SuggestionVoteRepository = FakeActivityRepository(currentUserId = "member"),
      fields: SuggestionFields = SuggestionFields(),
      formSession: SuggestionFormSession = session,
  ) {
    val viewModel =
        SuggestionFormViewModel(repository, TRIP_ID, trip, SavedStateHandle(), formSession)
    viewModel.edit { fields }
    compose.setContent {
      val state by viewModel.uiState.collectAsStateWithLifecycle()
      RoamigoTheme {
        SuggestionFormScreen(
            state,
            viewModel::edit,
            { viewModel.edit { it.copy(place = place) } },
            viewModel::submit,
            {},
        )
      }
    }
  }

  private fun gatedRepository(gate: CompletableDeferred<Unit>): SuggestionVoteRepository {
    val storage = FakeActivityRepository(currentUserId = "member")
    return object : SuggestionVoteRepository by storage {
      override suspend fun createSuggestionWithVote(
          tripId: String,
          suggestionId: String,
          draft: ActivityDraft,
          expectedAuthorId: String,
      ): SuggestionWithVote {
        gate.await()
        return storage.createSuggestionWithVote(tripId, suggestionId, draft, expectedAuthorId)
      }
    }
  }

  private fun label(id: Int) = compose.activity.getString(id)

  private fun text(id: Int) = compose.onNodeWithText(label(id))

  private fun node(tag: String) = compose.onNodeWithTag(tag)

  private fun close() = compose.onNodeWithContentDescription(label(R.string.activity_form_close))

  private val auth =
      FakeAuthRepository(
          AuthenticatedUser("member", "Member", null, null),
          initiallySignedIn = true,
      )
  private val session =
      SuggestionFormSession(
          auth,
          FakeTripRepository(
              trips = listOf(navigationTestTrip(TRIP_ID, trip.name)),
              currentUserId = "member",
          ),
          "member",
      )

  @Test
  fun labelsIdentifyRequiredAndOptionalFieldsAndEmptySubmissionShowsRequiredErrors() {
    openForm()
    text(R.string.suggestion_name).assertIsDisplayed()
    for ((tag, labelId) in
        listOf(
            ActivityFormTestTags.PLACE to R.string.suggestion_place,
            ActivityFormTestTags.DATE to R.string.suggestion_date,
            ActivityFormTestTags.TIME to R.string.suggestion_time,
        )) {
      node(tag)
          .performScrollTo()
          .assert(
              SemanticsMatcher.expectValue(
                  SemanticsProperties.ContentDescription,
                  listOf(label(labelId)),
              )
          )
    }
    text(R.string.suggestion_description).performScrollTo().assertIsDisplayed()

    node(ActivityFormTestTags.SUBMIT).performClick()
    text(R.string.suggestion_missing_name).performScrollTo().assertIsDisplayed()
    text(R.string.suggestion_missing_place).performScrollTo().assertIsDisplayed()
  }

  @Test
  fun proposedDateAndTimeCanBeSelectedAndClearedIndependently() {
    openForm()
    confirmPicker(ActivityFormTestTags.DATE, ActivityFormTestTags.DATE_DIALOG)
    node(ActivityFormTestTags.SUBMIT).performClick()
    text(R.string.suggestion_missing_time).performScrollTo().assertIsDisplayed()

    confirmPicker(ActivityFormTestTags.TIME, ActivityFormTestTags.TIME_DIALOG)
    text(R.string.suggestion_missing_time).assertDoesNotExist()
    clear(R.string.suggestion_clear_date)
    text(R.string.suggestion_missing_date).performScrollTo().assertIsDisplayed()
    clear(R.string.activity_form_time_clear)
    text(R.string.suggestion_missing_date).assertDoesNotExist()
  }

  private fun confirmPicker(field: String, dialog: String) {
    node(field).performScrollTo().performClick()
    compose.waitForTag(dialog)
    text(R.string.activity_form_dialog_confirm).performClick()
  }

  private fun clear(id: Int) {
    compose.onNodeWithContentDescription(label(id)).performScrollTo().performClick()
  }

  @Test
  fun outsideTripProposalDisplaysTheWarning() {
    val fields = SuggestionFields("Market", place, day.minusMonths(1), LocalTime.NOON)
    compose.setContent {
      RoamigoTheme { SuggestionFormScreen(SuggestionFormUiState(trip, fields), {}, {}, {}, {}) }
    }

    node(ActivityFormTestTags.OUTSIDE_TRIP).performScrollTo().assertIsDisplayed()
  }

  @Test
  fun savingDisablesEditingClosingAndSubmitting() {
    val gate = CompletableDeferred<Unit>()
    openForm(repository = gatedRepository(gate))
    node(ActivityFormTestTags.NAME).performTextInput("Market")
    node(ActivityFormTestTags.PLACE).performScrollTo().performClick()
    node(ActivityFormTestTags.SUBMIT).performClick()

    text(R.string.suggestion_saving).assertIsDisplayed()
    node(ActivityFormTestTags.SUBMIT).assertIsNotEnabled()
    close().assertIsNotEnabled()
    node(ActivityFormTestTags.NAME).assertIsNotEnabled()
    node(ActivityFormTestTags.PLACE).assertIsNotEnabled()
    node(ActivityFormTestTags.DATE).assertIsNotEnabled()
    node(ActivityFormTestTags.TIME).assertIsNotEnabled()
    node(ActivityFormTestTags.DESCRIPTION).assertIsNotEnabled()
    gate.complete(Unit)
  }

  @Test
  @Config(qualifiers = "w320dp-h480dp")
  fun smallPortraitFormKeepsSubmitVisibleWhileScrolling() = verifyScrollableForm()

  @Test
  @Config(qualifiers = "w640dp-h320dp-land")
  fun landscapeFormKeepsSubmitVisibleWhileScrolling() = verifyScrollableForm()

  private fun verifyScrollableForm() {
    openForm()
    node(ActivityFormTestTags.SUBMIT).assertIsDisplayed()
    node(ActivityFormTestTags.DESCRIPTION).performScrollTo().assertIsDisplayed()
    node(ActivityFormTestTags.SUBMIT).assertIsDisplayed()
  }

  @Test
  fun emptyPickersShowPlaceholdersAndCancellationLeavesThemEmpty() {
    openForm()
    for ((field, dialog, hint) in
        listOf(
            Triple(
                ActivityFormTestTags.DATE,
                ActivityFormTestTags.DATE_DIALOG,
                R.string.suggestion_date_hint,
            ),
            Triple(
                ActivityFormTestTags.TIME,
                ActivityFormTestTags.TIME_DIALOG,
                R.string.activity_form_time_placeholder,
            ),
        )) {
      node(field).performScrollTo()
      compose.onNodeWithText(label(hint), useUnmergedTree = true).assertIsDisplayed()
      node(field).performClick()
      compose.waitForTag(dialog)
      text(R.string.activity_form_dialog_cancel).performClick()
      compose.onNodeWithText(label(hint), useUnmergedTree = true).assertIsDisplayed()
    }
    compose.onNodeWithContentDescription(label(R.string.suggestion_clear_date)).assertDoesNotExist()
    node(ActivityFormTestTags.TIME_CLEAR).assertDoesNotExist()
  }

  @Test
  fun formShowsTripAndVotingContextInFieldOrderWithoutEndTimeOrDeletion() {
    openForm()
    node(ActivityFormTestTags.SCREEN).assertIsDisplayed()
    text(R.string.trip_add_suggestion).assertIsDisplayed()
    compose
        .onNodeWithText(compose.activity.getString(R.string.suggestion_trip_context, trip.name))
        .assertIsDisplayed()
    val fields =
        listOf(
            ActivityFormTestTags.NAME,
            ActivityFormTestTags.PLACE,
            ActivityFormTestTags.DATE,
            ActivityFormTestTags.TIME,
            ActivityFormTestTags.DESCRIPTION,
        )
    val positions = fields.map { node(it).fetchSemanticsNode().positionInRoot.y }
    assertTrue(positions.zipWithNext().all { (first, second) -> first < second })
    text(R.string.trip_add_suggestion_hint).performScrollTo().assertIsDisplayed()
    text(R.string.suggestion_submit).assertIsDisplayed()
    node(ActivityFormTestTags.DELETE).assertDoesNotExist()
    compose
        .onAllNodes(
            hasClickAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription)
        )
        .assertCountEquals(3)
  }

  @Test
  fun acknowledgedSaveShowsConfirmationAndForwardsClose() {
    lateinit var form: SuggestionFormViewModel
    var closed = false
    compose.runOnUiThread {
      form =
          ViewModelProvider(
              compose.activity,
              SuggestionFormViewModel.factory(
                  FakeActivityRepository(currentUserId = "member"),
                  TRIP_ID,
                  trip,
                  session,
              ),
          )[SuggestionFormViewModel::class.java]
      form.edit { SuggestionFields("Market", place) }
    }
    compose.setContent {
      val state by form.uiState.collectAsStateWithLifecycle()
      RoamigoTheme { SuggestionFormScreen(state, form::edit, {}, form::submit, { closed = true }) }
    }

    node(ActivityFormTestTags.SUBMIT).performClick()
    compose.runOnIdle { assertNotNull(form.consumeSaved()) }
    text(R.string.suggestion_added).performScrollTo().assertIsDisplayed()
    node(ActivityFormTestTags.SUBMIT).assertIsNotEnabled()
    close().performScrollTo().performClick()
    compose.runOnIdle { assertTrue(closed) }
  }

  @Test
  fun openDiscardDialogKeepsTheDraftAndUsesTheUpdatedCloseCallback() {
    val callbacks = mutableListOf<String>()
    val onClose = mutableStateOf<() -> Unit>({ callbacks.add("initial") })
    compose.setContent { TestRoute(onClose = onClose.value) }
    node(ActivityFormTestTags.NAME).performTextInput("Market")
    close().performClick()
    text(R.string.discard_changes_keep_editing).performClick()
    node(ActivityFormTestTags.NAME).assertTextContains("Market")
    close().performClick()
    val confirm = node(ActivityFormTestTags.DISCARD_CONFIRM)
    confirm.assertIsDisplayed()

    compose.runOnIdle { onClose.value = { callbacks.add("updated") } }
    confirm.performClick()

    compose.runOnIdle { assertEquals(listOf("updated"), callbacks) }
  }

  @Test
  fun pendingSaveUsesUpdatedCallbackWhenTheRouteResumes() {
    val gate = CompletableDeferred<Unit>()
    val repository = gatedRepository(gate)
    val callbacks = mutableListOf<String>()
    val onSaved = mutableStateOf<() -> Unit>({ callbacks.add("initial") })
    compose.setContent { TestRoute(repository = repository, onSaved = onSaved.value) }
    val form = fillRoute()
    node(ActivityFormTestTags.SUBMIT).performClick()
    compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
    gate.complete(Unit)
    compose.waitUntil(5_000) { form.uiState.value.pendingResult != null }
    compose.runOnIdle {
      assertTrue(callbacks.isEmpty())
      onSaved.value = { callbacks.add("updated") }
    }
    compose.waitForIdle()

    compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)

    compose.runOnIdle { assertEquals(listOf("updated"), callbacks) }
    text(R.string.suggestion_added).performScrollTo().assertIsDisplayed()
  }

  @Test
  fun accountSwitchDismissesThePickerAndInvalidatesTheRoute() {
    var invalidations = 0
    compose.setContent {
      TestRoute(
          onClose = { error("Account changes use the invalidation callback") },
          onSaved = { error("An invalidated form cannot report success") },
          onAccountInvalidated = { invalidations++ },
      )
    }
    node(ActivityFormTestTags.NAME).performTextInput("Market")
    node(ActivityFormTestTags.PLACE).performScrollTo().performClick()
    node(PlacePickerTestTags.QUERY).assertIsDisplayed()

    compose.runOnIdle { auth.setCurrentAccount(AuthenticatedUser("other", "Other", null, null)) }

    node(PlacePickerTestTags.QUERY).assertDoesNotExist()
    node(ActivityFormTestTags.NAME).assertDoesNotExist()
    compose.runOnIdle { assertEquals(1, invalidations) }
  }

  @Test
  fun nonCurrentRouteLeavesSuccessfulResultPending() {
    val gate = CompletableDeferred<Unit>()
    val repository = gatedRepository(gate)
    var current = true
    var deliveries = 0
    var closes = 0
    compose.setContent {
      TestRoute(
          repository = repository,
          isCurrent = { current },
          onSaved = { deliveries++ },
          onClose = { closes++ },
      )
    }
    val form = fillRoute()
    val queuedClose = close().clickAction()
    node(ActivityFormTestTags.SUBMIT).performClick()
    compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
    compose.runOnIdle { current = false }
    gate.complete(Unit)
    compose.waitUntil(5_000) { form.uiState.value.pendingResult != null }
    val result = form.uiState.value.pendingResult

    compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    compose.runOnIdle { queuedClose() }

    node(ActivityFormTestTags.DISCARD_CONFIRM).assertDoesNotExist()
    compose.runOnIdle {
      assertEquals(result, form.uiState.value.pendingResult)
      assertEquals(SuggestionSubmission.SAVED, form.uiState.value.submission)
      assertEquals(0, deliveries)
      assertEquals(0, closes)
    }
  }

  @Test
  fun backgroundInvalidationWaitsForTheCurrentRouteToResume() {
    var invalidations = 0
    compose.setContent { TestRoute(onAccountInvalidated = { invalidations++ }) }
    val form = fillRoute()
    compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
    compose.runOnIdle { auth.setCurrentAccount(null) }
    compose.waitUntil(5_000) { form.uiState.value.accountInvalidated }
    compose.runOnIdle { assertEquals(0, invalidations) }

    compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)

    node(ActivityFormTestTags.NAME).assertDoesNotExist()
    compose.runOnIdle { assertEquals(1, invalidations) }
  }

  @Test
  fun backgroundInvalidationIsNotDeliveredWhenTheRouteIsNoLongerCurrent() {
    var current = true
    var invalidations = 0
    compose.setContent {
      TestRoute(isCurrent = { current }, onAccountInvalidated = { invalidations++ })
    }
    val form = fillRoute()
    compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
    compose.runOnIdle { auth.setCurrentAccount(null) }
    compose.waitUntil(5_000) { form.uiState.value.accountInvalidated }
    compose.runOnIdle {
      assertEquals(0, invalidations)
      current = false
    }

    compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)

    node(ActivityFormTestTags.NAME).assertDoesNotExist()
    compose.runOnIdle { assertEquals(0, invalidations) }
  }

  @Test
  fun queuedPickerAndCloseActionsCannotInterruptSubmission() {
    val gate = CompletableDeferred<Unit>()
    val repository = gatedRepository(gate)
    var closes = 0
    var deliveries = 0
    compose.setContent {
      TestRoute(repository = repository, onClose = { closes++ }, onSaved = { deliveries++ })
    }
    val form = fillRoute()
    val queuedPicker = node(ActivityFormTestTags.PLACE).clickAction()
    val queuedClose = close().clickAction()

    compose.runOnIdle {
      form.submit()
      queuedPicker()
      queuedClose()
    }

    node(ActivityFormTestTags.NAME).assertIsDisplayed()
    node(PlacePickerTestTags.QUERY).assertDoesNotExist()
    node(ActivityFormTestTags.DISCARD_CONFIRM).assertDoesNotExist()
    compose.runOnIdle {
      assertTrue(form.uiState.value.saving)
      assertEquals(0, closes)
    }

    gate.complete(Unit)
    text(R.string.suggestion_added).performScrollTo().assertIsDisplayed()
    compose.runOnIdle { assertEquals(1, deliveries) }
  }

  @Test
  fun queuedPickerAndCloseActionsAreRejectedAfterSignOut() {
    var closes = 0
    var invalidations = 0
    compose.setContent {
      TestRoute(onClose = { closes++ }, onAccountInvalidated = { invalidations++ })
    }
    val form = fillRoute()
    val queuedPicker = node(ActivityFormTestTags.PLACE).clickAction()
    val queuedClose = close().clickAction()

    compose.runOnIdle {
      auth.setCurrentAccount(null)
      queuedPicker()
      queuedClose()
      assertTrue(form.uiState.value.accountInvalidated)
    }

    node(PlacePickerTestTags.QUERY).assertDoesNotExist()
    node(ActivityFormTestTags.DISCARD_CONFIRM).assertDoesNotExist()
    node(ActivityFormTestTags.NAME).assertDoesNotExist()
    compose.runOnIdle {
      assertEquals(0, closes)
      assertEquals(1, invalidations)
    }
  }

  @Test
  fun confirmingAPlaceUpdatesTheDraftAndCancellingAnotherPickKeepsIt() {
    val candidate = PlaceCandidate("market", "Café Romand", "Lausanne", "Provider")
    val places = FakePlaceRepository(search = { _, _ -> listOf(candidate) })
    compose.setContent { TestRoute(places = places) }
    val form = fillRoute()

    val picker = node(ActivityFormTestTags.PLACE)
    val query = node(PlacePickerTestTags.QUERY)
    picker.performScrollTo().performClick()
    query.performTextInput("café")
    val result = PlacePickerTestTags.candidate(candidate.id)
    compose.waitForTag(result)
    node(result).performClick()
    compose.waitForTag(PlacePickerTestTags.SELECTED)
    node(PlacePickerTestTags.CONFIRM).performClick()

    query.assertDoesNotExist()
    picker.assertTextContains(candidate.name)
    val selected = form.uiState.value.fields
    assertEquals(candidate.name, selected.place?.name)
    assertEquals("Market", selected.name)

    picker.performScrollTo().performClick()
    query.assertIsDisplayed()
    node(PlacePickerTestTags.CANCEL).performClick()

    query.assertDoesNotExist()
    picker.assertTextContains(candidate.name)
    compose.runOnIdle { assertEquals(selected, form.uiState.value.fields) }
  }

  @Composable
  private fun TestRoute(
      repository: SuggestionVoteRepository = remember {
        FakeActivityRepository(currentUserId = "member")
      },
      places: FakePlaceRepository = remember { FakePlaceRepository() },
      onClose: () -> Unit = {},
      isCurrent: () -> Boolean = { true },
      onSaved: () -> Unit = {},
      onAccountInvalidated: () -> Unit = {},
  ) {
    RoamigoTheme {
      SuggestionFormRoute(
          repository,
          places,
          TRIP_ID,
          trip,
          onClose,
          isCurrent,
          onSaved,
          session,
          onAccountInvalidated,
      )
    }
  }

  private fun fillRoute(): SuggestionFormViewModel = compose.runOnIdle {
    ViewModelProvider(compose.activity)[SuggestionFormViewModel::class.java].also {
      it.edit { SuggestionFields("Market", place) }
    }
  }

  private fun SemanticsNodeInteraction.clickAction(): () -> Boolean =
      checkNotNull(fetchSemanticsNode().config[SemanticsActions.OnClick].action)

  @Test
  fun tripVerificationFailureShowsRetryAndKeepsTheDraft() {
    val fields = SuggestionFields("Market", place)
    openForm(
        repository =
            SuggestionVoteRepository { _, _, _, _ ->
              throw AssertionError("Trip verification must precede creation")
            },
        fields = fields,
        formSession =
            SuggestionFormSession(
                session.auth,
                object : TripRepository by session.trips {
                  override suspend fun getCurrentTrip(tripId: String): Trip? {
                    throw IOException("offline")
                  }
                },
                session.userId,
            ),
    )

    node(ActivityFormTestTags.SUBMIT).performClick()
    node(ActivityFormTestTags.FAILURE).performScrollTo().assertIsDisplayed()
    text(R.string.suggestion_trip_check_failed).assertIsDisplayed()
    text(R.string.suggestion_retry).assertIsDisplayed()
    compose.onNodeWithText("Market").performScrollTo().assertIsDisplayed()
  }

  @Test
  fun networkFailureShowsRetryAndKeepsTheDraft() {
    openForm(
        repository =
            FakeActivityRepository(
                failure = ActivityCreationException.Network(),
                currentUserId = "member",
            ),
        fields = SuggestionFields("Market", place),
    )
    node(ActivityFormTestTags.SUBMIT).performClick()
    node(ActivityFormTestTags.FAILURE).performScrollTo().assertIsDisplayed()
    text(R.string.suggestion_network).assertIsDisplayed()
    text(R.string.suggestion_retry).assertIsDisplayed()
    compose.onNodeWithText("Market").performScrollTo().assertIsDisplayed()
  }
}
