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

  /** The account may not read this data, for example because it is not a member of the trip. */
  data object PermissionDenied : TripReadResult<Nothing>

  /** The account is absent or changed while the read was in progress. */
  data object SignedOut : TripReadResult<Nothing>
}

/** Applies [transform] to the value of a read that has one, and keeps every other outcome. */
internal inline fun <T, R> TripReadResult<T>.map(transform: (T) -> R): TripReadResult<R> =
    when (this) {
      is TripReadResult.ServerConfirmed -> TripReadResult.ServerConfirmed(transform(value))
      is TripReadResult.Cached -> TripReadResult.Cached(transform(value))
      TripReadResult.UnavailableOffline -> TripReadResult.UnavailableOffline
      TripReadResult.PermissionDenied -> TripReadResult.PermissionDenied
      TripReadResult.SignedOut -> TripReadResult.SignedOut
    }
