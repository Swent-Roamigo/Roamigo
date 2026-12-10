// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.voting

/** Trip access is independent of ballot observation and owner-decision write failures. */
sealed interface ResolutionEligibility {
  /** Whether the user may resolve is being checked. */
  data object Loading : ResolutionEligibility

  /** It could not be checked; [missingTrip] says the trip no longer exists. */
  data class Failed(val missingTrip: Boolean = false) : ResolutionEligibility

  /** The user is the owner or not, and [restriction] says what prevents them from resolving. */
  data class Ready(val isOwner: Boolean, val restriction: ResolutionRestriction? = null) :
      ResolutionEligibility

  val canResolve: Boolean
    get() = this is Ready && restriction == null
}

/** Why the user cannot resolve a tie. */
enum class ResolutionRestriction {
  READ_ONLY,
  NOT_MEMBER,
  ENDED,
}
