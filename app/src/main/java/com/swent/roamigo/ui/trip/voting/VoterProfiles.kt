// AI assistance was used for implementation support.
package com.swent.roamigo.ui.trip.voting

import androidx.compose.runtime.compositionLocalOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.swent.roamigo.model.trip.voting.VoteRepository
import com.swent.roamigo.model.users.UserRepository
import com.swent.roamigo.ui.map.MemberDisplayInfo
import com.swent.roamigo.ui.map.memberDisplayInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest

/**
 * Null disables attribution, while an empty map allows anonymous placeholders for missing profiles.
 */
internal val LocalVoterProfiles = compositionLocalOf<Map<String, MemberDisplayInfo>?> { null }

/** One membership check per visible voting destination, shared by every option and its dialog. */
internal class VoterProfilesViewModel(
    votes: VoteRepository,
    tripId: String,
    userId: String,
    private val users: UserRepository? = null,
) : ViewModel() {
  data class Access(val ids: Set<String>, val profiles: Map<String, MemberDisplayInfo> = emptyMap())

  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  val access =
      flow<Set<String>?> {
            emitAll(votes.observeConfirmedMemberIds(tripId))
            emit(null)
          }
          .catch { emit(null) }
          .transformLatest<Set<String>?, Access?> { ids ->
            if (ids == null || userId !in ids) {
              emit(null)
              return@transformLatest
            }
            emit(Access(ids))
            // Standalone detail has no trip header. Cancel its one batch lookup on revocation.
            if (users != null) {
              val loaded =
                  try {
                    users.getUsers(ids)
                  } catch (cancelled: CancellationException) {
                    throw cancelled
                  } catch (_: Exception) {
                    // Keep authorized access with empty profiles for anonymous placeholders.
                    // Wait for the next membership emission instead of retrying the lookup.
                    return@transformLatest
                  }
              val profiles =
                  loaded
                      .filter { it.uid in ids && it.displayName.isNotBlank() }
                      .associate { it.uid to memberDisplayInfo(it.uid, it) }
              emit(Access(ids, profiles))
            }
          }
          .stateIn(viewModelScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), null)
}
