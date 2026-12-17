// AI assistance was used for implementation support and code review.
package com.swent.roamigo.ui.friends

import com.swent.roamigo.model.friends.otherUserId
import com.swent.roamigo.model.toLocalDate
import com.swent.roamigo.model.trip.Trip
import com.swent.roamigo.model.users.User
import java.time.LocalDate
import java.time.ZoneId

/**
 * Represents an established friend displayed on the Friends screen.
 *
 * Travel statistics are presentation data supplied to the UI; this model does not calculate them.
 *
 * @property userId the identifier of the friend.
 * @property displayName the name displayed for the friend.
 * @property countriesVisited the number of countries, or null when unavailable.
 * @property tripsTogether the number of shared trips, or null when unavailable.
 * @property profilePictureUrl an optional avatar, with initials as the fallback.
 * @property friendshipId the relationship generation targeted by removal; null for display-only
 *   rows.
 * @property isProcessing whether an operation on this relationship is still completing.
 * @property sharedTrip the trip shared with the user that is under way, else the latest to have
 *   ended, else the next to start, or null when there is none.
 */
data class FriendUiModel(
    val userId: String,
    val displayName: String,
    val countriesVisited: Int? = null,
    val tripsTogether: Int? = null,
    val profilePictureUrl: String? = null,
    val friendshipId: String? = null,
    val isProcessing: Boolean = false,
    val sharedTrip: SharedTrip? = null,
)

/** An incoming request, including its generation so a stale selection cannot answer a newer one. */
data class IncomingFriendRequestUiModel(
    val requestId: String,
    val userId: String,
    val displayName: String,
    val profilePictureUrl: String? = null,
    val isProcessing: Boolean = false,
)

/**
 * Represents a pending friend request sent by the current user.
 *
 * @property userId the identifier of the user who received the request.
 * @property displayName the name displayed for that user.
 * @property countriesVisited the number of countries, or null when unavailable.
 * @property profilePictureUrl an optional avatar, with initials as the fallback.
 */
data class OutgoingFriendRequestUiModel(
    val userId: String,
    val displayName: String,
    val countriesVisited: Int? = null,
    val profilePictureUrl: String? = null,
    val requestId: String? = null,
    val isProcessing: Boolean = false,
)

/**
 * Represents the presentation state of the Friends list.
 *
 * @property friends established friendships displayed by the screen.
 * @property totalFriends how many friends the user has, which is more than [friends] while only the
 *   newest are loaded; null while the total is not known.
 * @property totalUnavailable whether reading the total failed, as opposed to still being read.
 * @property hasMoreFriends whether more friends can be loaded.
 * @property isLoadingMoreFriends whether a larger page was asked for and has not arrived yet.
 * @property outgoingRequests pending requests sent by the current user.
 * @property isLoading whether initial loading or a retry is in progress.
 * @property loadError a load failure, with any previously loaded rows retained.
 * @property incomingRequests pending requests that the current user may answer.
 * @property actionFailure the latest failed mutation, acknowledged when its feedback is dismissed.
 */
data class FriendsUiState(
    val friends: List<FriendUiModel> = emptyList(),
    val totalFriends: Int? = friends.size,
    val totalUnavailable: Boolean = false,
    val hasMoreFriends: Boolean = false,
    val isLoadingMoreFriends: Boolean = false,
    val outgoingRequests: List<OutgoingFriendRequestUiModel> = emptyList(),
    val isLoading: Boolean = false,
    val loadError: FriendsLoadError? = null,
    val incomingRequests: List<IncomingFriendRequestUiModel> = emptyList(),
    val actionFailure: FriendsActionFailure? = null,
)

/** Whether any established friendship or pending request is present in this state. */
internal val FriendsUiState.hasRelationships: Boolean
  get() = friends.isNotEmpty() || incomingRequests.isNotEmpty() || outgoingRequests.isNotEmpty()

/** Missing profiles retain their rows; unavailable travel statistics are left absent. */
internal fun FriendsState.toUiState(
    currentUserId: String,
    unknownTraveler: String,
): FriendsUiState =
    FriendsUiState(
        totalFriends = friendCount,
        totalUnavailable = friendCountUnavailable,
        hasMoreFriends = hasMoreFriends,
        isLoadingMoreFriends = isLoadingMoreFriends,
        friends =
            friends.mapNotNull { friendship ->
              val otherUserId = friendship.otherUserId(currentUserId) ?: return@mapNotNull null
              val profile = profiles[otherUserId]
              FriendUiModel(
                  userId = otherUserId,
                  displayName = profile.displayNameOr(unknownTraveler),
                  profilePictureUrl = profile?.profilePictureUrl,
                  friendshipId = friendship.uid,
                  isProcessing = friendship.uid in processingIds,
                  sharedTrip = sharedTrips[otherUserId],
              )
            },
        outgoingRequests =
            outgoingRequests.map { request ->
              val profile = profiles[request.recipientUserId]
              OutgoingFriendRequestUiModel(
                  userId = request.recipientUserId,
                  displayName = profile.displayNameOr(unknownTraveler),
                  profilePictureUrl = profile?.profilePictureUrl,
                  requestId = request.uid,
                  isProcessing = request.uid in processingIds,
              )
            },
        isLoading = isLoading,
        loadError = loadError,
        incomingRequests =
            incomingRequests.map { request ->
              val profile = profiles[request.senderUserId]
              IncomingFriendRequestUiModel(
                  requestId = request.uid,
                  userId = request.senderUserId,
                  displayName = profile.displayNameOr(unknownTraveler),
                  profilePictureUrl = profile?.profilePictureUrl,
                  isProcessing = request.uid in processingIds,
              )
            },
        actionFailure = actionFailure,
    )

private fun User?.displayNameOr(fallback: String): String =
    this?.displayName?.takeIf { it.isNotBlank() } ?: fallback

/** When a trip shared with a friend takes place, so the row can say which kind it is. */
enum class SharedTripTiming {
  NOW,
  LAST,
  NEXT,
}

/** The trip a friend shares with the user, with whether it is under way, past or coming. */
data class SharedTrip(val name: String, val timing: SharedTripTiming)

/**
 * The trip each of [friendIds] shares with the user, taken from the user's [trips]: the one under
 * way today, else the latest that started, else the next to start. A friend with no shared trip has
 * no entry.
 */
internal fun sharedTrips(
    trips: List<Trip>,
    friendIds: Set<String>,
    today: LocalDate,
    zone: ZoneId,
): Map<String, SharedTrip> {
  return friendIds
      .mapNotNull { friendId ->
        val shared = trips.filter { friendId in it.memberIds }
        val (started, upcoming) = shared.partition { it.startDate.toLocalDate(zone) <= today }
        val current =
            started.filter { it.endDate.toLocalDate(zone) >= today }.maxByOrNull { it.startDate }
        val last = started.maxWithOrNull(compareBy({ it.endDate }, { it.startDate }))
        val next = upcoming.minByOrNull { it.startDate }
        when {
          current != null -> SharedTrip(current.name, SharedTripTiming.NOW)
          last != null -> SharedTrip(last.name, SharedTripTiming.LAST)
          next != null -> SharedTrip(next.name, SharedTripTiming.NEXT)
          else -> null
        }?.let { friendId to it }
      }
      .toMap()
}
