// AI assistance was used for implementation support.
package com.swent.roamigo.model.trip

import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import com.swent.roamigo.model.FUNCTIONS_REGION
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

/** Why a trip could not be deleted, in terms the screen can explain. */
sealed class TripDeletionException(message: String, cause: Throwable? = null) :
    Exception(message, cause) {

  /** The signed-in user is not the trip owner, or is signed out. */
  class NotAllowed(cause: Throwable? = null) :
      TripDeletionException("Only the trip owner can delete the trip", cause)

  /** The request got no answer, or failed for a reason the user cannot fix. Retrying is safe. */
  class Unavailable(cause: Throwable? = null) :
      TripDeletionException("Trip deletion is unavailable", cause)
}

/**
 * Deletes trips. Clients can never delete a trip themselves, so this goes through a trusted
 * function.
 */
interface TripDeletionService {

  /**
   * Deletes [tripId] for every member, with its itinerary, votes, photos and pending invitations.
   *
   * Only the trip owner may do it. Deleting a trip that no longer exists succeeds, so a retry after
   * a lost answer is safe.
   *
   * @throws TripDeletionException.NotAllowed if the signed-in user is not the owner.
   * @throws TripDeletionException.Unavailable for any other failure.
   */
  suspend fun deleteTrip(tripId: String)
}

/**
 * The [TripDeletionService] that calls the `deleteTrip` Cloud Function.
 *
 * @param call sends the request for one trip; tests replace it to control the answer.
 */
class TripDeletionServiceFunctions(
    private val call: suspend (tripId: String) -> Unit = ::callDeleteTrip,
) : TripDeletionService {

  override suspend fun deleteTrip(tripId: String) {
    val id = validDocumentId(tripId)
    try {
      call(id)
    } catch (error: CancellationException) {
      throw error
    } catch (error: TripDeletionException) {
      throw error
    } catch (error: Exception) {
      throw TripDeletionException.Unavailable(error)
    }
  }
}

private suspend fun callDeleteTrip(tripId: String) {
  try {
    FirebaseFunctions.getInstance(FUNCTIONS_REGION)
        .getHttpsCallable("deleteTrip")
        .call(mapOf("tripId" to tripId))
        .await()
  } catch (error: FirebaseFunctionsException) {
    throw tripDeletionExceptionFor(error.code, error)
  }
}

/** Maps a Cloud Functions error code to the failure the screen explains. */
internal fun tripDeletionExceptionFor(
    code: FirebaseFunctionsException.Code,
    cause: Throwable? = null,
): TripDeletionException =
    when (code) {
      FirebaseFunctionsException.Code.PERMISSION_DENIED,
      FirebaseFunctionsException.Code.UNAUTHENTICATED -> TripDeletionException.NotAllowed(cause)
      else -> TripDeletionException.Unavailable(cause)
    }
