// AI assistance was used for implementation support.
package com.swent.roamigo.ui.placepicker

/** Stable semantics for picker interactions, shared by local and device tests. */
object PlacePickerTestTags {
  const val CHOOSE_ON_MAP = "place_picker_choose_on_map"
  const val VIEW_ON_MAP = "place_picker_view_on_map"
  const val MAP = "place_picker_map"
  const val MAP_BACK = "place_picker_map_back"
  const val MAP_NAME = "place_picker_map_name"
  const val MAP_MARKER = "place_picker_map_marker"
  const val MAP_ERROR = "place_picker_map_error"
  const val MAP_RETRY = "place_picker_map_retry"
  const val QUERY = "place_picker_query"
  const val LOADING = "place_picker_loading"
  const val EMPTY = "place_picker_empty"
  const val ERROR = "place_picker_error"
  const val RESOLVING = "place_picker_resolving"
  const val SELECTED = "place_picker_selected"
  const val RETRY = "place_picker_retry"
  const val SEARCH_EVERYWHERE = "place_picker_search_everywhere"
  const val CONFIRM = "place_picker_confirm"
  const val CANCEL = "place_picker_cancel"
  const val ATTRIBUTION = "place_picker_attribution"
  const val POPULAR = "place_picker_popular"
  const val POPULAR_LOADING = "place_picker_popular_loading"

  /** The tag of the search result with the ID [id]. */
  fun candidate(id: String) = "place_picker_candidate_$id"

  /** The tag of the popular place [name]. */
  fun popular(name: String) = "place_picker_popular_$name"

  /** The tag of the photo of the search result [id]. */
  fun candidatePhoto(id: String) = "place_picker_candidate_photo_$id"

  /** The tag of the type, such as "Museum", shown under the name of the search result [id]. */
  fun candidateCategory(id: String) = "place_picker_candidate_category_$id"

  /** The tag of the "result n of m" line of the search result [id]. */
  fun candidatePosition(id: String) = "place_picker_candidate_position_$id"
}
