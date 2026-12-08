// AI assistance was used for test development.
package com.swent.roamigo

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import com.google.android.gms.tasks.Tasks
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FirestoreSessionHostTest {
  @get:Rule val compose = createEmptyComposeRule()

  private val database = mock(FirebaseFirestore::class.java)

  @Test
  fun theAppRestartsWithAFreshTaskAfterSigningOut() {
    assertMainActivityRestartsAfterReset(null)
  }

  @Test
  fun theAppRestartsAndShowsTheErrorIfSignOutFailsAfterCacheCleanup() {
    assertMainActivityRestartsAfterReset(IllegalStateException("sign-out failed"))
  }

  private fun assertMainActivityRestartsAfterReset(failure: Exception?) {
    val app = RuntimeEnvironment.getApplication() as RoamigoApplication
    if (FirebaseApp.getApps(app).none { it.name == FirebaseApp.DEFAULT_APP_NAME }) {
      FirebaseApp.initializeApp(
          app,
          FirebaseOptions.Builder()
              .setApplicationId("1:1:android:offline-restart")
              .setProjectId("demo-roamigo")
              .setApiKey("fake-api-key")
              .build(),
      )
    }
    val replacement = mock(FirebaseFirestore::class.java)
    `when`(database.terminate()).thenReturn(Tasks.forResult(null))
    `when`(database.clearPersistence()).thenReturn(Tasks.forResult(null))

    mockStatic(FirebaseFirestore::class.java).use { factory ->
      factory
          .`when`<FirebaseFirestore> { FirebaseFirestore.getInstance() }
          .thenReturn(database, replacement)
      val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
      try {
        compose
            .onNodeWithTag(com.swent.roamigo.resources.C.Tag.main_screen_container)
            .assertExists()
        val result = runBlocking {
          app.firestoreSession.reset(beforeReset = {}, clearMetadata = {}) {
            if (failure != null) throw failure
          }
        }
        assertEquals(failure, result.exceptionOrNull())
        compose.waitForIdle()

        val restart = shadowOf(activity.get()).nextStartedActivity
        assertEquals(activity.get().componentName, restart.component)
        assertTrue(restart.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
        assertSame(replacement, app.firestoreSession.requireDatabase())
        if (failure != null) {
          assertEquals(
              app.getString(R.string.profile_sign_out_failed),
              ShadowToast.getTextOfLatestToast(),
          )
        }
      } finally {
        activity.pause().stop().destroy()
      }
    }
  }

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
