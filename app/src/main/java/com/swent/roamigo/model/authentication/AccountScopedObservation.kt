// AI assistance was used for implementation support.
package com.swent.roamigo.model.authentication

import android.util.Log
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

private const val TAG = "AccountObservation"

/**
 * Observes data for the signed-in account, optionally restricted to [requiredUserId]. Emits
 * [defaultValue] when the account scope changes or an observer fails.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T> AuthRepository.observeForAccount(
    defaultValue: T,
    requiredUserId: String? = null,
    observe: (String) -> Flow<T>,
): Flow<T> =
    observeCurrentUser()
        .map { user -> user?.uid?.takeIf { requiredUserId == null || it == requiredUserId } }
        .distinctUntilChanged()
        .flatMapLatest { userId ->
          flow {
            emit(defaultValue)
            if (userId != null) {
              emitAll(
                  observe(userId).map { value ->
                    // Data can arrive before the auth observer reports the account change.
                    if (getCurrentUser()?.uid == userId) value else defaultValue
                  }
              )
            }
          }
              .catch { error ->
                Log.w(TAG, "Account data observation failed", error)
                emit(defaultValue)
              }
        }
        .catch { error ->
          Log.w(TAG, "Auth state observation failed", error)
          emit(defaultValue)
        }
