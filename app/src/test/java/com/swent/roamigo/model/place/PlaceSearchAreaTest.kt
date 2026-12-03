// AI assistance was used for implementation support.
package com.swent.roamigo.model.place

import com.swent.roamigo.model.TripLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaceSearchAreaTest {
  private val london = TripLocation(51.5, -0.12, "London", "GB")
  private val paris = TripLocation(48.85, 2.35, "Paris", "FR")
  private val unknown = TripLocation(38.7, -9.1, "Lisbon")

  @Test
  fun aTripWithoutDestinationsHasNoArea() {
    assertNull(placeSearchAreaOf(emptyList()))
  }

  @Test
  fun theFirstDestinationRanksTheResultsAndItsCountryLimitsThem() {
    assertEquals(
        PlaceSearchArea(PlaceProximity(51.5, -0.12), setOf("GB"), "London", "GB"),
        placeSearchAreaOf(listOf(london)),
    )
  }

  @Test
  fun everyCountryOfARouteIsAllowed() {
    assertEquals(
        PlaceSearchArea(PlaceProximity(51.5, -0.12), setOf("GB", "FR"), "London", "GB"),
        placeSearchAreaOf(listOf(london, paris, london)),
    )
  }

  @Test
  fun aDestinationWithoutACountryOnlyRanksSoNoPlaceIsHidden() {
    assertEquals(
        PlaceSearchArea(PlaceProximity(51.5, -0.12), emptySet(), "London", "GB"),
        placeSearchAreaOf(listOf(london, unknown)),
    )
    assertEquals(
        PlaceSearchArea(PlaceProximity(38.7, -9.1), emptySet(), "Lisbon"),
        placeSearchAreaOf(listOf(unknown)),
    )
  }

  @Test
  fun anAreaWithoutCountriesDoesNotLimitTheSearchToAny() {
    assertEquals(emptySet<String>(), PlaceSearchArea(PlaceProximity(51.5, -0.12)).countryCodes)
  }

  @Test
  fun theCityIsTheNameBeforeTheFirstComma() {
    val area = placeSearchAreaOf(listOf(TripLocation(48.85, 2.35, "Paris, Île-de-France", "FR")))

    assertEquals("Paris", area?.city)
  }

  @Test
  fun aBlankNameLeavesTheCityUnknown() {
    assertNull(placeSearchAreaOf(listOf(TripLocation(48.85, 2.35, " , France")))?.city)
  }

  @Test
  fun theCityKeepsItsOwnCountryOnATripThroughSeveralCountries() {
    val area =
        placeSearchAreaOf(
            listOf(
                TripLocation(51.5, -0.12, "London, England", "GB"),
                TripLocation(48.85, 2.35, "Paris, France", "FR"),
            )
        )

    assertEquals("GB", area?.cityCountryCode)
    assertEquals(setOf("GB", "FR"), area?.countryCodes)
  }

  @Test
  fun aFirstDestinationWithoutACountryLeavesTheCityCountryUnknown() {
    assertNull(placeSearchAreaOf(listOf(TripLocation(48.85, 2.35, "Paris")))?.cityCountryCode)
  }
}
