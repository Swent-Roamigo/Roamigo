// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.trip.history

import java.time.LocalDate

/** A past trip as the history lists it. */
data class TripHistoryItemUiModel(
    val id: String,
    val name: String,
    val destinations: List<String>,
    val startDate: LocalDate,
    val endDate: LocalDate,
    val travelerCount: Int,
)

/** What the trip history shows: loading, an error, or the past trips. */
sealed interface TripHistoryUiState {
  /** The past trips are being loaded. */
  data object Loading : TripHistoryUiState

  /** The past [trips], most recent first. */
  data class Success(val trips: List<TripHistoryItemUiModel>) : TripHistoryUiState

  /** The trips could not be loaded. */
  data class Error(val message: String) : TripHistoryUiState
}
