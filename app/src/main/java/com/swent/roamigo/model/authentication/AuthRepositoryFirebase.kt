// AI assistance was used for implementation support.
package com.swent.roamigo.model.authentication

import androidx.credentials.Credential
import androidx.credentials.CustomCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.Companion.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import com.google.firebase.Firebase
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await

/**
 * A Firebase implementation of [AuthRepository].
 *
 * Extracts the Google ID token from a supplied credential and authenticates with Firebase.
 *
 * Adapted from the SwEnt bootcamp:
 * https://github.com/swent-epfl/public/blob/main/bootcamp/deliverables/B3/1-Authentication.md
 *
 * @param auth The [FirebaseAuth] instance for Firebase authentication.
 * @param helper A [GoogleSignInHelper] to extract Google ID token credentials and convert them to
 *   Firebase credentials.
 * @param canSignIn Returns false while the previous account's local data is being cleared; sign-in
 *   then fails without contacting Firebase.
 */
class AuthRepositoryFirebase(
    private val auth: FirebaseAuth = Firebase.auth,
    private val helper: GoogleSignInHelper = DefaultGoogleSignInHelper(),
    private val canSignIn: () -> Boolean = { true },
) : AuthRepository {

  override suspend fun signInWithGoogle(credential: Credential): Result<AuthenticatedUser> {
    return try {
      if (credential is CustomCredential && credential.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
        val idToken = helper.extractIdTokenCredential(credential.data).idToken
        val firebaseCred = helper.toFirebaseCredential(idToken)

        if (!canSignIn()) return Result.failure(AuthException.Unknown())
        val user =
            auth.signInWithCredential(firebaseCred).await().user
                ?: return Result.failure(AuthException.Unknown())

        Result.success(user.toAuthenticatedUser())
      } else {
        Result.failure(AuthException.InvalidCredential())
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      val failure =
          when (e) {
            is FirebaseNetworkException -> AuthException.Network(e)
            is FirebaseAuthInvalidCredentialsException,
            is GoogleIdTokenParsingException -> AuthException.InvalidCredential(e)
            else -> AuthException.Unknown(e)
          }
      Result.failure(failure)
    }
  }

  override fun getCurrentUser(): AuthenticatedUser? = auth.currentUser?.toAuthenticatedUser()

  override fun observeCurrentUser(): Flow<AuthenticatedUser?> = callbackFlow {
    val listener = FirebaseAuth.AuthStateListener { trySend(it.currentUser?.toAuthenticatedUser()) }
    auth.addAuthStateListener(listener)
    awaitClose { auth.removeAuthStateListener(listener) }
  }

  private fun FirebaseUser.toAuthenticatedUser() =
      AuthenticatedUser(
          uid = uid,
          displayName = displayName,
          email = email,
          photoUrl = photoUrl?.toString(),
      )

  override fun signOut(): Result<Unit> {
    return try {
      // Firebase sign out
      auth.signOut()

      Result.success(Unit)
    } catch (e: Exception) {
      Result.failure(
          IllegalStateException("Logout failed: ${e.localizedMessage ?: "Unexpected error."}", e)
      )
    }
  }
}
