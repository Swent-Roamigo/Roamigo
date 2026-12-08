// AI assistance was used for implementation support and code review.
package com.swent.roamigo.model.trip

/** An account's trip read result, independent of the persistence implementation. */
sealed interface TripReadResult<out T> {
  /** The server confirmed the value, including a missing trip or an empty collection. */
  data class ServerConfirmed<T>(val value: T) : TripReadResult<T>

  /** The value is available locally and may be stale or include unconfirmed changes. */
  data class Cached<T>(val value: T) : TripReadResult<T>

  /** The server could not be reached and no usable local result is known. */
  data object UnavailableOffline : TripReadResult<Nothing>

  data object PermissionDenied : TripReadResult<Nothing>

  /** The account is absent or changed while the read was in progress. */
  data object SignedOut : TripReadResult<Nothing>
}
