// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip.activity

import com.swent.roamigo.model.trip.ActivityType

/**
 * A failure to edit or remove an accepted activity.
 *
 * [ActivityRepository.updateActivity] and [ActivityRepository.deleteActivity] report persistence
 * and validation failures through this type so callers can handle them without depending on
 * Firebase. Creation failures use [ActivityCreationException].
 */
sealed class ActivityChangeException(message: String, cause: Throwable? = null) :
    Exception(message, cause) {

  /** The new details were rejected before anything was saved. */
  class Validation(val errors: List<ActivityDraftError>) :
      ActivityChangeException("Invalid activity details: ${errors.joinToString()}")

  /** No user is signed in. */
  class NotAuthenticated(cause: Throwable? = null) :
      ActivityChangeException("A signed-in user is required to change an activity", cause)

  /** The data source refused the change for the current user. */
  class PermissionDenied(cause: Throwable? = null) :
      ActivityChangeException("Permission denied while changing the activity", cause)

  /** No activity with this ID exists in the trip, for example because a member removed it. */
  class NotFound : ActivityChangeException("The activity no longer exists")

  /** The document is not an accepted activity, so it cannot be changed this way. */
  class NotAccepted(val existing: ActivityType) :
      ActivityChangeException("Cannot change a $existing activity as an accepted one")

  /** The data source could not be reached. */
  class Network(cause: Throwable? = null) :
      ActivityChangeException("Network error while changing the activity", cause)

  /** Any other failure. */
  class Unknown(cause: Throwable?) :
      ActivityChangeException("Unexpected error while changing the activity", cause)
}
