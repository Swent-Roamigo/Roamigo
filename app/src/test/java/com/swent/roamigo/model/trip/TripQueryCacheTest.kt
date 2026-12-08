// AI assistance was used for test development and code review.
package com.swent.roamigo.model.trip

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripQueryCacheTest {
  private val store = ControlledStore()
  private val trip = "lisbon"
  private val account = "alice"
  private val itinerary = TripReadQuery.Activities(trip)
  private val confirmedAt = Instant.parse("2026-12-03T09:00:00Z")

  @Test
  fun unavailableStorageDoesNotInventOfflineData() = runTest {
    val cache = TripQueryCache(store)
    store.failReads = true
    store.failWrites = true

    cache.recordServerResult(account, itinerary, empty = true)
    assertFalse(cache.wasConfirmedEmpty(account, itinerary))
    assertNull(cache.lastConfirmedPlanRefresh(account, trip))
    assertNull(cache.recordPlanRefresh(account, trip, confirmedAt, itineraryEmpty = true))

    store.failReads = false
    store.failWrites = false
    assertFalse(cache.wasConfirmedEmpty(account, itinerary))
    assertNull(cache.lastConfirmedPlanRefresh(account, trip))
  }

  @Test
  fun failedRefreshWriteKeepsTheLastStoredConfirmation() = runTest {
    val cache = TripQueryCache(store)
    cache.recordPlanRefresh(account, trip, confirmedAt, itineraryEmpty = true)
    store.failWrites = true

    assertEquals(
        confirmedAt,
        cache.recordPlanRefresh(account, trip, confirmedAt.plusSeconds(60), itineraryEmpty = false),
    )
    assertTrue(cache.wasConfirmedEmpty(account, itinerary))
  }

  @Test
  fun laterConfirmationReplacesTimeAndEmptyStatusAfterClockMovesBack() = runTest {
    val cache = TripQueryCache(store)
    val incorrectTime = confirmedAt.plusSeconds(86_400)
    cache.recordPlanRefresh(account, trip, incorrectTime, itineraryEmpty = true)
    assertTrue(cache.wasConfirmedEmpty(account, itinerary))

    assertEquals(
        confirmedAt,
        cache.recordPlanRefresh(account, trip, confirmedAt, itineraryEmpty = false),
    )
    assertEquals(confirmedAt, cache.lastConfirmedPlanRefresh(account, trip))
    assertFalse(cache.wasConfirmedEmpty(account, itinerary))
  }

  @Test
  fun signOutClearsMetadataAndRejectsLateResults() = runTest {
    var activeAccount: String? = account
    val cache = TripQueryCache(store) { it == activeAccount }
    cache.recordPlanRefresh(account, trip, confirmedAt, itineraryEmpty = true)
    cache.recordServerResult(account, TripReadQuery.Trips, empty = true)

    activeAccount = null
    cache.clear()
    cache.recordServerResult(account, TripReadQuery.Trips, empty = true)
    assertNull(cache.recordPlanRefresh(account, trip, confirmedAt, itineraryEmpty = true))
    assertFalse(cache.wasConfirmedEmpty(account, TripReadQuery.Trips))
    assertFalse(cache.wasConfirmedEmpty(account, itinerary))
    assertNull(cache.lastConfirmedPlanRefresh(account, trip))
  }

  private class ControlledStore : DataStore<Preferences> {
    private val values = MutableStateFlow(emptyPreferences())
    var failReads = false
    var failWrites = false

    override val data = flow {
      if (failReads) throw IOException("Could not read preferences")
      emitAll(values)
    }

    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
      if (failWrites) throw IOException("Could not write preferences")
      return transform(values.value).also { values.value = it }
    }
  }
}
