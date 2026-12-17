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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest

/**
 * Null disables attribution, while an empty map allows anonymous placeholders for missing profiles.
 */
internal val LocalVoterProfiles = compositionLocalOf<Map<String, MemberDisplayInfo>?> { null }

internal fun interface VoterProfileSource {
  fun profiles(ids: Set<String>): Flow<Map<String, MemberDisplayInfo>?>

  class Trip : VoterProfileSource {
    private val members = MutableStateFlow<Map<String, MemberDisplayInfo>?>(null)

    override fun profiles(ids: Set<String>) = members.asStateFlow()

    fun updateMembers(profiles: Map<String, MemberDisplayInfo>?) {
      members.value = profiles
    }
  }

  class Detail(private val users: UserRepository) : VoterProfileSource {
    override fun profiles(ids: Set<String>) =
        flow<Map<String, MemberDisplayInfo>?> {
          emit(null)
          val loaded =
              try {
                users.getUsers(ids)
              } catch (cancelled: CancellationException) {
                throw cancelled
              } catch (_: Exception) {
                // Keep anonymous placeholders until the next membership emission.
                emptyList()
              }
          emit(
              loaded
                  .filter { it.displayName.isNotBlank() }
                  .associate { it.uid to memberDisplayInfo(it.uid, it) }
          )
        }
  }
}

/** One membership check per visible voting destination, shared by every option and its dialog. */
internal class VoterProfilesViewModel<S : VoterProfileSource>(
    votes: VoteRepository,
    tripId: String,
    userId: String,
    val source: S,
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
            emitAll(
                source.profiles(ids).map { profiles ->
                  profiles?.let { Access(ids, it.filterKeys { id -> id in ids }) }
                }
            )
          }
          .stateIn(viewModelScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), null)
}
