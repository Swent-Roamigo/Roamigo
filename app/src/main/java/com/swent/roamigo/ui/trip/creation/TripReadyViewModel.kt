// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.creation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.swent.roamigo.model.toLocalDate
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.trip.TripRepository
import com.swent.roamigo.model.trip.isOrganizer
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the trip-ready screen shows: loading, an error, or the new trip. */
sealed interface TripReadyState {
  /** The trip is being loaded. */
  data object Loading : TripReadyState

  /** The trip could not be loaded. */
  data object Error : TripReadyState

  /** The trip, with its dates, its length in [days] and whether the user may invite people. */
  data class Ready(
      val trip: Trip,
      val startDate: LocalDate,
      val endDate: LocalDate,
      val days: Long,
      val canInvite: Boolean = false,
  ) : TripReadyState
}

/** Loads the trip that was just created and whether the user may invite people to it. */
class TripReadyViewModel(
    private val repository: TripRepository,
    private val tripId: String,
    private val currentUserId: String? = null,
) : ViewModel() {
  private val mutableState = MutableStateFlow<TripReadyState>(TripReadyState.Loading)
  val state = mutableState.asStateFlow()

  private var loadJob: Job? = null

  init {
    retry()
  }

  /** Loads the trip again. */
  fun retry() {
    loadJob?.cancel()
    mutableState.value = TripReadyState.Loading
    loadJob = viewModelScope.launch {
      try {
        val trip = repository.getTrip(tripId)
        val zone = ZoneId.systemDefault()
        val start = trip?.startDate?.toLocalDate(zone)
        val end = trip?.endDate?.toLocalDate(zone)
        mutableState.value =
            if (
                trip == null ||
                    trip.uid != tripId ||
                    trip.destinations.isEmpty() ||
                    trip.destinations.any { it.name.isBlank() } ||
                    start == null ||
                    end == null ||
                    end.isBefore(start)
            ) {
              TripReadyState.Error
            } else {
              TripReadyState.Ready(
                  trip = trip,
                  startDate = start,
                  endDate = end,
                  days = ChronoUnit.DAYS.between(start, end) + 1,
                  canInvite = trip.isOrganizer(currentUserId),
              )
            }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        mutableState.value = TripReadyState.Error
      }
    }
  }
}
