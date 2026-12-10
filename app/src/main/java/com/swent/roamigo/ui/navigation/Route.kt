// Implemented with assistance from Claude (Anthropic) and OpenAI Codex.
package com.swent.roamigo.ui.navigation

import android.net.Uri
import androidx.navigation.NavBackStackEntry
import com.swent.roamigo.ui.trip.activity.ActivityFormTrip
import java.time.LocalDate

// The activity form's trip name and dates, read back by activityFormTrip(). Kept outside Route,
// whose every constant is a destination.
private const val ACTIVITY_FORM_TRIP = "tripName={tripName}&startDate={startDate}&endDate={endDate}"
internal const val HIGHLIGHTED_VOTE_ID_ARG = "highlightedVoteId"

/** Navigation route names, defined once so screens and tests never repeat string literals. */
object Route {
  const val PERMISSIONS = "permissions"
  const val AUTHENTICATION = "authentication"
  const val TRIPS = "trips"
  const val PROFILE = "profile"
  const val NOTIFICATIONS = "notifications"
  const val INCOMING_INVITATIONS = "incoming_invitations"
  const val FRIENDS = "friends"
  const val FRIENDS_SEARCH = "friends/search"
  const val NEW_TRIP = "new_trip"
  const val TRIP_READY = "trip/{tripId}/ready"

  /** The screen shown after trip [tripId] was created. */
  fun tripReady(tripId: String): String = "trip/${Uri.encode(tripId)}/ready"

  const val TRIP_HISTORY = "trip_history"
  const val EXPLORED_WORLD = "explored_world"
  const val TRIP_DETAILS = "trip/{tripId}/details?readOnly={readOnly}&initialTab={initialTab}"
  const val TRIP_DETAILS_FOR_VOTE = "trip/{tripId}/details/votes/{$HIGHLIGHTED_VOTE_ID_ARG}"
  const val VOTE = "trip/{tripId}/vote/{voteId}?readOnly={readOnly}"
  const val NEW_VOTE = "trip/{tripId}/new_vote"
  const val NEW_ACTIVITY = "trip/{tripId}/new_activity?$ACTIVITY_FORM_TRIP&day={day}"
  const val NEW_SUGGESTION = "trip/{tripId}/new_suggestion?$ACTIVITY_FORM_TRIP"
  const val EDIT_ACTIVITY = "trip/{tripId}/activity/{activityId}/edit?$ACTIVITY_FORM_TRIP"
  const val MEMBERS = "trip/{tripId}/members"
  const val TRIP_OVERVIEW_MAP = "trip_overview_map"
  const val JOIN = "join/{token}"

  /** The screen that joins a trip with the invitation [token]. */
  fun join(token: String): String = "join/${Uri.encode(token)}"

  /**
   * The screen of trip [tripId], on its map when [openMap] is true; a [readOnly] trip cannot be
   * changed.
   */
  fun tripDetails(tripId: String, readOnly: Boolean = false, openMap: Boolean = false): String =
      "trip/${Uri.encode(tripId)}/details?readOnly=$readOnly&initialTab=${if (openMap) "map" else "detail"}"

  /** Opens [tripId] on the Votes tab and highlights [voteId]. */
  internal fun tripDetailsForVote(tripId: String, voteId: String): String =
      "trip/${Uri.encode(tripId)}/details/votes/${Uri.encode(voteId)}"

  /** The screen of the vote [voteId]. */
  fun vote(tripId: String, voteId: String, readOnly: Boolean = false): String =
      "trip/${Uri.encode(tripId)}/vote/${Uri.encode(voteId)}?readOnly=$readOnly"

  /** The members of trip [tripId]. */
  fun members(tripId: String): String = "trip/${Uri.encode(tripId)}/members"

  /** The form for a new vote in trip [tripId]. */
  fun newVote(tripId: String): String = "trip/${Uri.encode(tripId)}/new_vote"

  /**
   * Opens the activity form for [trip], whose name and dates the trip screen already has, on [day],
   * or on the trip's first day when it is `null`.
   */
  fun newActivity(tripId: String, trip: ActivityFormTrip, day: LocalDate? = null): String =
      "trip/${Uri.encode(tripId)}/new_activity?${trip.toQuery()}" +
          day?.let { "&day=$it" }.orEmpty()

  /** Opens a suggestion form with the trip name and dates used to render its draft. */
  fun newSuggestion(tripId: String, trip: ActivityFormTrip): String =
      "trip/${Uri.encode(tripId)}/new_suggestion?${trip.toQuery()}"

  /** Opens the activity form to change the activity [activityId] of [trip]. */
  fun editActivity(tripId: String, activityId: String, trip: ActivityFormTrip): String =
      "trip/${Uri.encode(tripId)}/activity/${Uri.encode(activityId)}/edit?${trip.toQuery()}"

  /** Fills [ACTIVITY_FORM_TRIP] with this trip. */
  private fun ActivityFormTrip.toQuery(): String =
      "tripName=${Uri.encode(name)}&startDate=$startDate&endDate=$endDate"
}

// Argument names are written in the route patterns above, so they are read back in one place.

/** The trip this destination was opened for. */
internal fun NavBackStackEntry.tripId(): String = requireNotNull(tripIdOrNull())

/** The trip argument for this entry, if the destination supplied one. */
internal fun NavBackStackEntry.tripIdOrNull(): String? = arguments?.getString("tripId")

/** The invitation token this destination was opened for. */
internal fun NavBackStackEntry.token(): String = requireNotNull(arguments?.getString("token"))

/** The activity this destination was opened for. */
internal fun NavBackStackEntry.activityId(): String =
    requireNotNull(arguments?.getString("activityId"))

/** The trip name and dates given to the activity and suggestion forms. */
internal fun NavBackStackEntry.activityFormTrip(): ActivityFormTrip {
  /** The route argument [name]; throws if it is missing. */
  fun argument(name: String): String =
      requireNotNull(arguments?.getString(name)) { "Missing route argument $name" }
  return ActivityFormTrip(
      name = argument("tripName"),
      startDate = LocalDate.parse(argument("startDate")),
      endDate = LocalDate.parse(argument("endDate")),
  )
}

/** The day given to [Route.newActivity], or `null` when the form starts on the trip's first day. */
internal fun NavBackStackEntry.activityFormDay(): LocalDate? =
    arguments?.getString("day")?.let(LocalDate::parse)

/** The vote this destination was opened for. */
internal fun NavBackStackEntry.voteId(): String = requireNotNull(arguments?.getString("voteId"))

/** Whether the destination was opened read-only, as for a past trip. */
internal fun NavBackStackEntry.isReadOnly(): Boolean = arguments?.getString("readOnly") == "true"

/** Whether a trip should open on its Map tab. */
internal fun NavBackStackEntry.opensMap(): Boolean = arguments?.getString("initialTab") == "map"

/** The vote to highlight on this trip, or `null` on the ordinary trip route. */
internal fun NavBackStackEntry.highlightedVoteId(): String? =
    arguments?.getString(HIGHLIGHTED_VOTE_ID_ARG)
