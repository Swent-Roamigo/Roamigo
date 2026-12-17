// AI assistance was used for implementation support.
package com.swent.roamigo.ui.map

import com.google.firebase.Timestamp
import com.swent.roamigo.model.trip.TravelMode
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripStatus
import com.swent.roamigo.ui.photos.PhotographerNamesState
import org.junit.Assert.assertEquals
import org.junit.Test

class TripMapUiStateTest {

  @Test
  fun namesAreLoadingWhileTheTripIsRead() {
    assertEquals(PhotographerNamesState.LOADING, TripMapUiState.Loading.photographerNamesState)
  }

  @Test
  fun aLoadedTripTellsHowFarItsNamesWereRead() {
    val loaded = TripMapUiState.Loaded(trip, TripMapViewport.None, members = emptyMap())

    assertEquals(PhotographerNamesState.LOADED, loaded.photographerNamesState)
    PhotographerNamesState.entries.forEach { state ->
      assertEquals(state, loaded.copy(photographerNamesState = state).photographerNamesState)
    }
  }

  @Test
  fun aTripThatCouldNotBeReadHasNoNamesToShow() {
    assertEquals(
        PhotographerNamesState.UNAVAILABLE,
        TripMapUiState.Error("Unable to load the trip.").photographerNamesState,
    )
  }

  private val trip =
      Trip(
          uid = "trip",
          name = "Trip",
          description = null,
          destinations = emptyList(),
          startDate = Timestamp(0, 0),
          endDate = Timestamp(0, 0),
          flexibleDates = false,
          travelMode = TravelMode.SOLO,
          travelerCount = 1,
          ownerId = "alice",
          memberIds = listOf("alice"),
          status = TripStatus.PLANNED,
          createdAt = Timestamp(0, 0),
      )
}
