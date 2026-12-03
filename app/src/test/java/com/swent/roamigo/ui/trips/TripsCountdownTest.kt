package com.swent.roamigo.ui.trips

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TripsCountdownTest {
  private fun stateWith(badge: MainTripBadge?) =
      TripsUiState(
          isLoading = false,
          mainTrip = MainTripUiModel("t", "Barcelona", "8 Oct", 1, 0, emptyList(), badge),
      )

  @Test
  fun theCountdownFollowsTheBadgeOfTheMainTrip() {
    assertEquals(
        TripsCountdown.InProgress("Barcelona"),
        stateWith(MainTripBadge.InProgress).countdown,
    )
    assertEquals(
        TripsCountdown.StartsToday("Barcelona"),
        stateWith(MainTripBadge.StartsToday).countdown,
    )
    assertEquals(
        TripsCountdown.StartsIn("Barcelona", 12),
        stateWith(MainTripBadge.StartsIn(12)).countdown,
    )
  }

  @Test
  fun withoutABadgeOrATripThereIsNoCountdown() {
    assertNull(stateWith(null).countdown)
    assertNull(TripsUiState().countdown)
  }
}
