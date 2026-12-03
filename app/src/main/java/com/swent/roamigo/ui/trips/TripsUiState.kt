// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trips

import androidx.annotation.StringRes
import com.swent.roamigo.model.destination.DestinationPhoto
import com.swent.roamigo.model.weather.WeatherCondition
import java.time.LocalDate

/**
 * Represents all presentation state required by the Trips Home screen.
 *
 * @property isLoading whether the initial trip data is being loaded.
 * @property isRefreshing whether previously loaded trip data is being refreshed.
 * @property refreshError the message resource shown alongside previously loaded data if refresh
 *   fails.
 * @property errorMessage the user-facing loading error, or `null` when no error is present.
 * @property greeting the time-dependent greeting displayed in the header.
 * @property todayLabel today's date, written out, shown in the header.
 * @property currentUserName the current user's display name shown in the header.
 * @property currentUserInitial the initial displayed in the current user's avatar.
 * @property mainTrip the trip highlighted on the screen, or `null` when none is available.
 * @property nextActivity the next accepted activity of the highlighted trip, or `null` when absent.
 * @property otherTrips the remaining ongoing and upcoming trips below the highlighted trip.
 */
data class TripsUiState(
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    @StringRes val refreshError: Int? = null,
    @StringRes val errorMessage: Int? = null,
    val greeting: String = "",
    val todayLabel: String = "",
    val currentUserName: String = "",
    val currentUserInitial: String = "",
    val currentUserPhotoUrl: String? = null,
    val mainTrip: MainTripUiModel? = null,
    val nextActivity: ActivityCardUiModel? = null,
    val otherTrips: List<OtherTripUiModel> = emptyList(),
    val mainTripPhoto: DestinationPhoto? = null,
    val mainTripPhotoAttempt: Int = 0,
    /** The forecast chip on the main trip card, or null when there is none to show. */
    val mainTripWeather: WeatherChipUiModel? = null,
) {
  /** How soon the highlighted trip is, for the header, or `null` when there is no such trip. */
  val countdown: TripsCountdown?
    get() {
      val trip = mainTrip ?: return null
      return when (val badge = trip.badge) {
        MainTripBadge.InProgress -> TripsCountdown.InProgress(trip.name)
        MainTripBadge.StartsToday -> TripsCountdown.StartsToday(trip.name)
        is MainTripBadge.StartsIn -> TripsCountdown.StartsIn(trip.name, badge.days)
        null -> null
      }
    }
}

/** The countdown to the highlighted trip that the Trips home header shows next to the date. */
sealed interface TripsCountdown {
  val tripName: String

  /** The trip has started and is not over. */
  data class InProgress(override val tripName: String) : TripsCountdown

  /** The trip starts today. */
  data class StartsToday(override val tripName: String) : TripsCountdown

  /** The trip starts in [days] days. */
  data class StartsIn(override val tripName: String, val days: Int) : TripsCountdown
}

/**
 * Represents the trip highlighted on the Trips Home screen.
 *
 * @property id the unique identifier of the trip.
 * @property name the trip name displayed to the user.
 * @property dateRange the formatted start and end dates.
 * @property durationDays the inclusive number of calendar days in the trip.
 * @property stopCount the number of accepted activities belonging to the trip.
 * @property memberInitials up to three member initials displayed on the trip card.
 * @property badge the trip's presentation status, or `null` when no badge should be displayed.
 * @property canInvite whether the current user is the trip organizer.
 */
data class MainTripUiModel(
    val id: String,
    val name: String,
    val dateRange: String,
    val durationDays: Int,
    val stopCount: Int,
    val memberInitials: List<String>,
    val badge: MainTripBadge?,
    val canInvite: Boolean = false,
)

/**
 * The weather the main trip card shows: one day, one temperature.
 *
 * @property date the day the forecast is for: today during the trip, else the first trip day.
 * @property isToday whether [date] is today, so the card can say "Today" instead of the weekday.
 * @property condition the forecast sky for [date], drawn as the chip's icon and read in its
 *   description.
 * @property highCelsius the day's highest temperature in whole degrees.
 */
data class WeatherChipUiModel(
    val date: LocalDate,
    val isToday: Boolean,
    val condition: WeatherCondition,
    val highCelsius: Int,
)

/** Trip status rendered with localized strings by the main card. */
sealed interface MainTripBadge {
  data object InProgress : MainTripBadge

  data object StartsToday : MainTripBadge

  data class StartsIn(val days: Int) : MainTripBadge
}

/**
 * Represents an upcoming activity displayed in the "Next up" section.
 *
 * @property id the unique identifier of the activity.
 * @property name the activity name displayed to the user.
 * @property subtitle the formatted trip-day, date, and time information.
 */
data class ActivityCardUiModel(
    val id: String,
    val name: String,
    val subtitle: String,
)

/**
 * Represents an ongoing or upcoming trip displayed in the secondary trip list.
 *
 * @property id the unique identifier of the trip.
 * @property name the trip name displayed to the user.
 * @property dateRange the formatted start and end dates.
 * @property memberCount the number of members belonging to the trip.
 * @property isInProgress whether the trip is active or has reached its local start day.
 */
data class OtherTripUiModel(
    val id: String,
    val name: String,
    val dateRange: String,
    val memberCount: Int,
    val isInProgress: Boolean = false,
)
