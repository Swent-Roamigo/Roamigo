// AI assistance was used for test development.
package com.swent.roamigo

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.FirebaseFirestore
import com.swent.roamigo.model.authentication.FirestoreSession
import com.swent.roamigo.model.place.FakePlaceRepository
import com.swent.roamigo.model.trip.FakeTripRepository
import com.swent.roamigo.model.trip.activity.FakeActivityRepository
import com.swent.roamigo.ui.theme.RoamigoTheme
import com.swent.roamigo.ui.trip.activity.ActivityFormFixtures
import com.swent.roamigo.ui.trip.activity.ActivityFormMode
import com.swent.roamigo.ui.trip.activity.ActivityFormRoute
import com.swent.roamigo.ui.trip.activity.ActivityFormTestTags
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FirestoreSessionHostTest {
  @get:Rule val compose = createEmptyComposeRule()

  private val database = mock(FirebaseFirestore::class.java)

  @Test
  fun activityDraftRestoresFromTheBundleInAFreshActivityAndSession() {
    val first = Robolectric.buildActivity(ComponentActivity::class.java).setup()
    first.get().showForm(FirestoreSession { database })
    compose.onNodeWithTag(ActivityFormTestTags.NAME).performTextInput("Dinner at the market")
    compose.waitForIdle()

    val saved = Bundle()
    first.pause().saveInstanceState(saved).stop().destroy()
    val second = Robolectric.buildActivity(ComponentActivity::class.java).setup(saved)
    try {
      val reopenedDatabase = mock(FirebaseFirestore::class.java)
      second.get().showForm(FirestoreSession { reopenedDatabase })
      compose.onNodeWithTag(ActivityFormTestTags.NAME).assertTextContains("Dinner at the market")
    } finally {
      second.pause().stop().destroy()
    }
  }

  @Test
  fun replacementDropsTheOldFormAndRequestsARestart() {
    val replacement = mock(FirebaseFirestore::class.java)
    val clients = listOf(database, replacement).iterator()
    val session = FirestoreSession(clients::next)
    `when`(database.terminate()).thenReturn(Tasks.forResult(null))
    `when`(database.clearPersistence()).thenReturn(Tasks.forResult(null))
    val restartErrors = mutableListOf<Throwable?>()
    val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
    try {
      activity.get().showForm(session) { restartErrors.add(it) }
      compose.onNodeWithTag(ActivityFormTestTags.NAME).assertExists()

      runBlocking { session.reset(beforeReset = {}, clearMetadata = {}, signOut = {}).getOrThrow() }

      compose.onNodeWithTag(ActivityFormTestTags.NAME).assertDoesNotExist()
      compose.runOnIdle { assertEquals(listOf<Throwable?>(null), restartErrors) }
    } finally {
      activity.pause().stop().destroy()
    }
  }

  private fun ComponentActivity.showForm(
      session: FirestoreSession,
      onDatabaseReplaced: (Throwable?) -> Unit = { error("Unexpected Firestore replacement") },
  ) {
    val activities = FakeActivityRepository()
    val trips = FakeTripRepository()
    val places = FakePlaceRepository()
    setContent {
      RoamigoTheme {
        FirestoreSessionHost(session, onDatabaseReplaced) {
          ActivityFormRoute(
              activityRepository = activities,
              tripRepository = trips,
              placeRepository = places,
              mode =
                  ActivityFormMode.Create(ActivityFormFixtures.TRIP_ID, ActivityFormFixtures.day),
              trip = ActivityFormFixtures.trip,
              onClose = {},
              onActivitySaved = {},
          )
        }
      }
    }
  }
}
