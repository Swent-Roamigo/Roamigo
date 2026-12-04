// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip.suggestion

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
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
import com.swent.roamigo.model.trip.FakeTripRepository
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
  ) {
    val viewModel = SuggestionFormViewModel(repository, TRIP_ID, trip, SavedStateHandle(), session)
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
    close().performClick()
    compose.runOnIdle { assertTrue(closed) }
  }

  @Test
  fun openDiscardDialogKeepsTheDraftAndUsesTheUpdatedCloseCallback() {
    val callbacks = mutableListOf<String>()
    val onClose = mutableStateOf<() -> Unit>({ callbacks.add("initial") })
    val repository = FakeActivityRepository(currentUserId = "member")
    val places = FakePlaceRepository()
    compose.setContent {
      RoamigoTheme {
        SuggestionFormRoute(
            repository,
            places,
            TRIP_ID,
            trip,
            onClose.value,
            { true },
            {},
            session,
            {},
        )
      }
    }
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
    val places = FakePlaceRepository()
    val callbacks = mutableListOf<String>()
    val onSaved = mutableStateOf<() -> Unit>({ callbacks.add("initial") })
    compose.setContent {
      RoamigoTheme {
        SuggestionFormRoute(
            repository,
            places,
            TRIP_ID,
            trip,
            {},
            { true },
            onSaved.value,
            session,
            {},
        )
      }
    }
    val form = compose.runOnIdle {
      ViewModelProvider(compose.activity)[SuggestionFormViewModel::class.java].also {
        it.edit { SuggestionFields("Market", place) }
      }
    }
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
      RoamigoTheme {
        SuggestionFormRoute(
            repository = FakeActivityRepository(currentUserId = "member"),
            placeRepository = FakePlaceRepository(),
            tripId = TRIP_ID,
            trip = trip,
            onClose = { error("Account changes use the invalidation callback") },
            isCurrent = { true },
            onSaved = { error("An invalidated form cannot report success") },
            session = session,
            onAccountInvalidated = { invalidations++ },
        )
      }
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
