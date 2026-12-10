// AI assistance was used for implementation support.
package com.swent.roamigo.ui.heatmap

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Contract for loading visits without depending on a concrete repository. */
fun interface VisitedCountryCounts {
  /** How often the user has been to each country, by country code. */
  suspend fun visitCounts(): Map<String, Int>
}

/** What the travel heatmap shows: loading, an error, or the visit count of each country. */
sealed interface TravelHeatmapUiState {
  /** The counts are being loaded. */
  data object Loading : TravelHeatmapUiState

  /** The [visitCounts] by country code. */
  data class Success(
      val visitCounts: Map<String, Int>,
  ) : TravelHeatmapUiState

  /** The counts could not be loaded. */
  data object Error : TravelHeatmapUiState
}

/** Counts how often the user has been to each country, from the completed trips. */
class TravelHeatmapViewModel(
    private val source: VisitedCountryCounts,
) : ViewModel() {

  private val _uiState = MutableStateFlow<TravelHeatmapUiState>(TravelHeatmapUiState.Loading)

  val uiState = _uiState.asStateFlow()

  private var loadJob: Job? = null

  init {
    refresh()
  }

  /** Loads the counts again. */
  fun refresh() {
    loadJob?.cancel()
    _uiState.value = TravelHeatmapUiState.Loading

    loadJob = viewModelScope.launch {
      try {
        val counts =
            source.visitCounts().filter { (code, visits) ->
              code.length == 2 && code.all { it in 'A'..'Z' } && visits > 0
            }

        _uiState.value = TravelHeatmapUiState.Success(counts)
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        _uiState.value = TravelHeatmapUiState.Error
      }
    }
  }

  companion object {
    fun factory(
        source: VisitedCountryCounts,
    ): ViewModelProvider.Factory =
        object : ViewModelProvider.Factory {
          @Suppress("UNCHECKED_CAST")
          override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(TravelHeatmapViewModel::class.java))
            return TravelHeatmapViewModel(source) as T
          }
        }
  }
}
