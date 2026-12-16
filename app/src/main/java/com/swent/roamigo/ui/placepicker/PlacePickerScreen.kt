// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.placepicker

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.swent.roamigo.R
import com.swent.roamigo.model.TripLocation
import com.swent.roamigo.model.place.MAX_PLACE_QUERY_LENGTH
import com.swent.roamigo.model.place.MIN_PLACE_QUERY_LENGTH
import com.swent.roamigo.model.place.PlaceCandidate
import com.swent.roamigo.model.place.PlacePhoto
import com.swent.roamigo.model.place.PopularPlace
import com.swent.roamigo.ui.theme.Spacing
import java.text.NumberFormat

/** Renders picker state and forwards actions without owning the caller's draft. */
@Composable
fun PlacePickerScreen(
    state: PlacePickerUiState,
    onQueryChange: (String) -> Unit,
    onCandidateClick: (PlaceCandidate) -> Unit,
    onRetry: () -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    onChooseOnMap: () -> Unit = {},
    onSearchEverywhere: () -> Unit = {},
    onPopularPlaceClick: (PopularPlace) -> Unit = {},
) {
  Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    Column(
        Modifier.safeDrawingPadding().imePadding().padding(Spacing.screenPadding),
        verticalArrangement = Arrangement.spacedBy(Spacing.small),
    ) {
      Column(
          Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
          verticalArrangement = Arrangement.spacedBy(Spacing.medium),
      ) {
        PickerHeader(finished = state.finished, onCancel = onCancel)
        PlaceQueryField(
            initialQuery = state.query,
            prefilled = state.queryIsPrefilled,
            enabled = !state.finished,
            onQueryChange = onQueryChange,
            onSearch = onRetry,
        )
        SelectedPlaceLabel(state.selectedLocation)
        SearchContent(
            state,
            onCandidateClick = onCandidateClick,
            onSearchEverywhere = onSearchEverywhere,
            onPopularPlaceClick = onPopularPlaceClick,
        )
        SearchErrorSection(state, onRetry)
        IdleRetryButton(state, onRetry)
        // Search Box supplies a plain-text notice. Never interpret provider text as markup or URLs.
        state.attribution?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
      }
      PickerActions(
          state,
          onChooseOnMap = onChooseOnMap,
          onConfirm = onConfirm,
      )
    }
  }
}

@Composable
private fun PickerHeader(finished: Boolean, onCancel: () -> Unit) {
  Row {
    IconButton(
        onClick = onCancel,
        enabled = !finished,
        modifier = Modifier.testTag(PlacePickerTestTags.CANCEL),
    ) {
      Icon(
          Icons.AutoMirrored.Filled.ArrowBack,
          contentDescription = stringResource(R.string.place_picker_cancel),
      )
    }
    Text(
        stringResource(R.string.place_picker_title),
        style = MaterialTheme.typography.headlineMedium,
    )
  }
}

@Composable
private fun SelectedPlaceLabel(selected: TripLocation?) {
  selected?.let {
    Text(
        stringResource(R.string.place_picker_selected, it.name),
        style = MaterialTheme.typography.titleMedium,
        modifier =
            Modifier.testTag(PlacePickerTestTags.SELECTED).semantics {
              liveRegion = LiveRegionMode.Polite
            },
    )
  }
}

/** What fills the page under the field: the resolving spinner, or the content of the search. */
@Composable
private fun SearchContent(
    state: PlacePickerUiState,
    onCandidateClick: (PlaceCandidate) -> Unit,
    onSearchEverywhere: () -> Unit,
    onPopularPlaceClick: (PopularPlace) -> Unit,
) {
  if (state.resolvingCandidateId != null) {
    Column(Modifier.testTag(PlacePickerTestTags.RESOLVING)) {
      CircularProgressIndicator()
      Text(stringResource(R.string.place_picker_resolving))
    }
    return
  }
  when (state.searchStatus) {
    PlaceSearchStatus.INITIAL ->
        InitialHint(state) { PopularSuggestions(state, onPopularPlaceClick) }
    PlaceSearchStatus.LOADING -> {
      CircularProgressIndicator(Modifier.testTag(PlacePickerTestTags.LOADING))
      Text(stringResource(R.string.place_picker_searching))
    }
    PlaceSearchStatus.EMPTY -> {
      Text(
          stringResource(R.string.place_picker_empty),
          Modifier.testTag(PlacePickerTestTags.EMPTY),
      )
      if (state.limitedToCountries) SearchEverywhereButton(onSearchEverywhere)
    }
    PlaceSearchStatus.ERROR -> Unit
    PlaceSearchStatus.RESULTS -> {
      CandidateResults(state, onCandidateClick)
      if (state.limitedToCountries) SearchEverywhereButton(onSearchEverywhere)
    }
  }
}

@Composable
private fun CandidateResults(
    state: PlacePickerUiState,
    onCandidateClick: (PlaceCandidate) -> Unit,
) {
  // Results that read identically are numbered, since only their distance tells them apart.
  val positions =
      remember(state.candidates) {
        buildMap {
          state.candidates
              .groupBy { it.name to it.address }
              .values
              .filter { it.size > 1 }
              .forEach { group -> group.forEachIndexed { i, c -> put(c.id, i + 1 to group.size) } }
        }
      }
  state.candidates.forEach { candidate ->
    CandidateRow(
        candidate = candidate,
        position = positions[candidate.id],
        photo = state.photos[candidate.id],
        enabled = !state.finished,
        onClick = { onCandidateClick(candidate) },
    )
  }
  if (state.photos.isNotEmpty()) {
    Text(
        stringResource(R.string.place_picker_photo_credit),
        style = MaterialTheme.typography.bodySmall,
    )
  }
}

@Composable
private fun CandidateRow(
    candidate: PlaceCandidate,
    position: Pair<Int, Int>?,
    photo: PlacePhoto?,
    enabled: Boolean,
    onClick: () -> Unit,
) {
  OutlinedButton(
      onClick = onClick,
      enabled = enabled,
      modifier = Modifier.fillMaxWidth().testTag(PlacePickerTestTags.candidate(candidate.id)),
  ) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Spacing.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(Modifier.weight(1f)) {
        Text(candidate.name, style = MaterialTheme.typography.titleSmall)
        candidate.category?.let {
          Text(
              it.replaceFirstChar(Char::uppercase),
              style = MaterialTheme.typography.labelMedium,
              color = MaterialTheme.colorScheme.primary,
              modifier = Modifier.testTag(PlacePickerTestTags.candidateCategory(candidate.id)),
          )
        }
        candidate.address?.takeIf(String::isNotBlank)?.let {
          Text(it, style = MaterialTheme.typography.bodyMedium)
        }
        candidate.distanceMeters?.let {
          Text(distanceText(it), style = MaterialTheme.typography.bodySmall)
        }
        position?.let { (index, count) ->
          Text(
              stringResource(R.string.place_picker_same_name, index, count),
              style = MaterialTheme.typography.bodySmall,
              modifier = Modifier.testTag(PlacePickerTestTags.candidatePosition(candidate.id)),
          )
        }
      }
      photo?.let {
        AsyncImage(
            model = it.imageUrl,
            // Decorative: the button already says the name.
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier =
                Modifier.size(CANDIDATE_PHOTO_SIZE)
                    .clip(MaterialTheme.shapes.small)
                    .testTag(PlacePickerTestTags.candidatePhoto(candidate.id)),
        )
      }
    }
  }
}

/** The error under the results, with a retry when trying again can help. */
@Composable
private fun SearchErrorSection(state: PlacePickerUiState, onRetry: () -> Unit) {
  val error = state.resolutionError ?: state.searchError ?: return
  Text(
      stringResource(error.messageResource()),
      color = MaterialTheme.colorScheme.error,
      modifier =
          Modifier.testTag(PlacePickerTestTags.ERROR).semantics {
            liveRegion = LiveRegionMode.Polite
          },
  )
  if (error == PlacePickerError.UNAVAILABLE || error == PlacePickerError.INVALID_PLACE) {
    RetryButton(enabled = !state.finished, onRetry = onRetry)
  }
}

/** Retry for a query that was typed but never searched, for instance after the keyboard closed. */
@Composable
private fun IdleRetryButton(state: PlacePickerUiState, onRetry: () -> Unit) {
  val neverSearched =
      state.searchStatus == PlaceSearchStatus.INITIAL &&
          state.resolvingCandidateId == null &&
          state.query.trim().length >= MIN_PLACE_QUERY_LENGTH &&
          state.resolutionError == null
  if (neverSearched) RetryButton(enabled = !state.finished, onRetry = onRetry)
}

@Composable
private fun RetryButton(enabled: Boolean, onRetry: () -> Unit) {
  TextButton(
      onClick = onRetry,
      enabled = enabled,
      modifier = Modifier.testTag(PlacePickerTestTags.RETRY),
  ) {
    Text(stringResource(R.string.place_picker_retry))
  }
}

/**
 * The actions pinned under the scrolling content: the map, the attribution and the confirmation.
 */
@Composable
private fun PickerActions(
    state: PlacePickerUiState,
    onChooseOnMap: () -> Unit,
    onConfirm: () -> Unit,
) {
  val hasSelection = state.selectedLocation != null
  OutlinedButton(
      onClick = onChooseOnMap,
      enabled = !state.finished,
      modifier =
          Modifier.fillMaxWidth()
              .testTag(
                  if (hasSelection) PlacePickerTestTags.VIEW_ON_MAP
                  else PlacePickerTestTags.CHOOSE_ON_MAP
              ),
  ) {
    Text(
        stringResource(
            if (hasSelection) R.string.place_picker_view_on_map
            else R.string.place_picker_choose_on_map
        )
    )
  }
  val uriHandler = LocalUriHandler.current
  TextButton(
      onClick = { uriHandler.openUri("https://www.mapbox.com/about/maps/") },
      modifier = Modifier.testTag(PlacePickerTestTags.ATTRIBUTION),
  ) {
    Text(stringResource(R.string.place_picker_attribution))
  }
  Button(
      onClick = onConfirm,
      enabled = state.canConfirm,
      modifier = Modifier.fillMaxWidth().testTag(PlacePickerTestTags.CONFIRM),
  ) {
    Text(
        text =
            state.selectedLocation?.let {
              stringResource(R.string.place_picker_confirm_named, it.name)
            } ?: stringResource(R.string.place_picker_confirm),
        modifier = Modifier.weight(1f),
        textAlign = TextAlign.Center,
    )
  }
}

@StringRes
private fun PlacePickerError.messageResource(): Int =
    when (this) {
      PlacePickerError.CONFIGURATION -> R.string.place_picker_configuration
      PlacePickerError.INVALID_TOKEN -> R.string.place_picker_invalid_token
      PlacePickerError.QUOTA -> R.string.place_picker_quota
      PlacePickerError.INVALID_PLACE -> R.string.place_picker_invalid_place
      PlacePickerError.UNAVAILABLE -> R.string.place_picker_unavailable
    }

/** What to tell the user before any search: the minimum length, or where to start. */
@Composable
private fun InitialHint(state: PlacePickerUiState, suggestions: @Composable () -> Unit = {}) {
  if (state.query.isNotBlank() && state.query.trim().length < MIN_PLACE_QUERY_LENGTH) {
    Text(
        pluralStringResource(
            R.plurals.place_picker_short_query,
            MIN_PLACE_QUERY_LENGTH,
            MIN_PLACE_QUERY_LENGTH,
        )
    )
  } else if (state.selectedLocation == null && state.resolutionError == null) {
    Text(stringResource(R.string.place_picker_initial))
    suggestions()
  }
}

/**
 * The search field. The text that came with the picker (the activity's name) is selected the first
 * time the user touches the field, so typing replaces it instead of having to delete it first.
 *
 * The query only changes through this field, so the text is kept here: syncing it back from the
 * view model would reset it to an older value while the user is still typing.
 */
@Composable
private fun PlaceQueryField(
    initialQuery: String,
    prefilled: Boolean,
    enabled: Boolean,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
) {
  var field by remember { mutableStateOf(TextFieldValue(initialQuery)) }
  var selectAllPending by rememberSaveable { mutableStateOf(prefilled) }
  OutlinedTextField(
      value = field,
      onValueChange = { new ->
        if (new.text != field.text) {
          selectAllPending = false
          field = new.limitedTo(MAX_PLACE_QUERY_LENGTH)
          onQueryChange(field.text)
        } else if (selectAllPending) {
          // A tap on the field only moves the cursor, after focus was gained. The first one selects
          // the whole text instead of placing the cursor.
          selectAllPending = false
          field = new.copy(selection = TextRange(0, new.text.length))
        } else {
          field = new
        }
      },
      singleLine = true,
      keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
      keyboardActions = KeyboardActions(onSearch = { onSearch() }),
      label = { Text(stringResource(R.string.place_picker_search)) },
      enabled = enabled,
      modifier =
          Modifier.fillMaxWidth().testTag(PlacePickerTestTags.QUERY).onFocusChanged {
            if (it.isFocused && selectAllPending) {
              field = field.copy(selection = TextRange(0, field.text.length))
            }
          },
  )
}

/** "350 m" below a kilometre, otherwise kilometres with one decimal in the user's number format. */
@Composable
private fun distanceText(meters: Int): String =
    if (meters < METERS_PER_KILOMETER) stringResource(R.string.place_picker_distance_m, meters)
    else {
      val locale = LocalConfiguration.current.locales[0]
      val format =
          remember(locale) {
            NumberFormat.getNumberInstance(locale).apply {
              minimumFractionDigits = 1
              maximumFractionDigits = 1
            }
          }
      stringResource(
          R.string.place_picker_distance_km,
          format.format(meters / METERS_PER_KILOMETER.toDouble()),
      )
    }

private const val METERS_PER_KILOMETER = 1000

/** The popular places once found, or a placeholder while they are looked up. */
@Composable
private fun PopularSuggestions(state: PlacePickerUiState, onClick: (PopularPlace) -> Unit) {
  if (state.showPopularPlaces) {
    PopularPlaces(state.popularCity, state.popularPlaces, onClick)
  } else if (state.showPopularPlacesLoading) {
    PopularPlacesLoading(state.popularCity)
  }
}

/** Holds the place of the popular places while they are looked up, which can take seconds. */
@Composable
private fun PopularPlacesLoading(city: String?) {
  Column(
      Modifier.fillMaxWidth().testTag(PlacePickerTestTags.POPULAR_LOADING).semantics {
        // Announced when it appears, so a screen-reader user hears that places are being looked up.
        liveRegion = LiveRegionMode.Polite
      },
      verticalArrangement = Arrangement.spacedBy(Spacing.small),
  ) {
    PopularHeading(city)
    CircularProgressIndicator()
    Text(
        stringResource(R.string.place_picker_popular_loading),
        style = MaterialTheme.typography.bodySmall,
    )
  }
}

@Composable
private fun PopularHeading(city: String?) {
  Text(
      if (city == null) stringResource(R.string.place_picker_popular)
      else stringResource(R.string.place_picker_popular_in, city),
      style = MaterialTheme.typography.titleMedium,
      modifier = Modifier.semantics { heading() },
  )
}

/** The best-known places of the trip's city, shown while the search box is still empty. */
@Composable
private fun PopularPlaces(
    city: String?,
    places: List<PopularPlace>,
    onClick: (PopularPlace) -> Unit,
) {
  Column(
      Modifier.fillMaxWidth().testTag(PlacePickerTestTags.POPULAR),
      verticalArrangement = Arrangement.spacedBy(Spacing.small),
  ) {
    PopularHeading(city)
    places.forEach { popular ->
      OutlinedButton(
          onClick = { onClick(popular) },
          modifier =
              Modifier.fillMaxWidth().testTag(PlacePickerTestTags.popular(popular.place.name)),
      ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
              popular.place.name,
              style = MaterialTheme.typography.titleSmall,
              modifier = Modifier.weight(1f),
          )
          AsyncImage(
              model = popular.photo.imageUrl,
              // Decorative: the button already says the name.
              contentDescription = null,
              contentScale = ContentScale.Crop,
              modifier = Modifier.size(48.dp).clip(MaterialTheme.shapes.small),
          )
        }
      }
    }
    Text(
        stringResource(R.string.place_picker_photo_credit),
        style = MaterialTheme.typography.bodySmall,
    )
  }
}

/** Offered while the search is limited to the trip's countries, in case the place is elsewhere. */
@Composable
private fun SearchEverywhereButton(onClick: () -> Unit) {
  TextButton(
      onClick = onClick,
      modifier = Modifier.testTag(PlacePickerTestTags.SEARCH_EVERYWHERE),
  ) {
    Text(stringResource(R.string.place_picker_search_everywhere))
  }
}

private fun TextFieldValue.limitedTo(length: Int): TextFieldValue =
    if (text.length <= length) this
    else copy(text = text.take(length), selection = TextRange(length))

private val CANDIDATE_PHOTO_SIZE = 48.dp
