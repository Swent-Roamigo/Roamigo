// AI assistance was used for code review and implementation support.
package com.swent.roamigo.model.authentication

import android.net.Uri
import android.os.Bundle
import androidx.credentials.CustomCredential
import com.google.android.gms.tasks.Tasks
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.AuthCredential
import com.google.firebase.auth.AuthResult
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseUser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class AuthRepositoryFirebaseTest {
  // Structurally valid JWT for the SDK parser; no real account or signing key is used.
  private val idToken =
      "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ0ZXN0IiwiZW1haWwiOiJ0ZXN0QGV4YW1wbGUuY29tIn0.c2lnbmF0dXJl"
  private val auth = mock(FirebaseAuth::class.java)
  private val firebaseCredential = mock(AuthCredential::class.java)
  private val helper =
      object : GoogleSignInHelper {
        override fun extractIdTokenCredential(bundle: Bundle) =
            GoogleIdTokenCredential.Builder().setId("test@example.com").setIdToken(idToken).build()

        override fun toFirebaseCredential(idToken: String): AuthCredential {
          assertEquals(this@AuthRepositoryFirebaseTest.idToken, idToken)
          return firebaseCredential
        }
      }
  private val repository = AuthRepositoryFirebase(auth, helper)

  private fun credential() =
      CustomCredential(GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL, Bundle())

  private val expectedUser =
      AuthenticatedUser("user-id", "Test User", "test@example.com", "https://example.com/photo.jpg")

  private fun firebaseUser(): FirebaseUser {
    val user = mock(FirebaseUser::class.java)
    `when`(user.uid).thenReturn(expectedUser.uid)
    `when`(user.displayName).thenReturn(expectedUser.displayName)
    `when`(user.email).thenReturn(expectedUser.email)
    `when`(user.photoUrl).thenReturn(Uri.parse(expectedUser.photoUrl))
    return user
  }

  @Test
  fun validCredentialAuthenticatesWithFirebase() = runTest {
    val result = mock(AuthResult::class.java)
    val user = firebaseUser()
    `when`(result.user).thenReturn(user)
    `when`(auth.signInWithCredential(firebaseCredential)).thenReturn(Tasks.forResult(result))
    val signInResult = repository.signInWithGoogle(credential())
    assertTrue(signInResult.exceptionOrNull()?.message, signInResult.isSuccess)
    assertEquals(expectedUser, signInResult.getOrThrow())
    verify(auth).signInWithCredential(firebaseCredential)
  }

  @Test
  fun signInIsBlockedDuringCacheReset() = runTest {
    val repository = AuthRepositoryFirebase(auth, helper, canSignIn = { false })

    assertTrue(repository.signInWithGoogle(credential()).exceptionOrNull() is AuthException.Unknown)
    verifyNoInteractions(auth)
  }

  @Test
  fun unsupportedCredentialDoesNotContactFirebase() = runTest {
    val result = repository.signInWithGoogle(CustomCredential("unsupported", Bundle()))
    assertTrue(result.exceptionOrNull() is AuthException.InvalidCredential)
    verifyNoInteractions(auth)
  }

  @Test
  fun missingFirebaseUserFailsSignIn() = runTest {
    `when`(auth.signInWithCredential(firebaseCredential))
        .thenReturn(Tasks.forResult(mock(AuthResult::class.java)))
    assertTrue(repository.signInWithGoogle(credential()).exceptionOrNull() is AuthException.Unknown)
  }

  @Test
  fun firebaseFailureIsReturned() = runTest {
    val failure = IllegalStateException("offline")
    `when`(auth.signInWithCredential(firebaseCredential)).thenReturn(Tasks.forException(failure))
    val result = repository.signInWithGoogle(credential())
    assertTrue(result.exceptionOrNull() is AuthException.Unknown)
    assertSame(failure, result.exceptionOrNull()?.cause)
  }

  @Test
  fun firebaseNetworkFailureIsClassifiedAndPreservesCause() = runTest {
    val failure = FirebaseNetworkException("offline")
    `when`(auth.signInWithCredential(firebaseCredential)).thenReturn(Tasks.forException(failure))
    val result = repository.signInWithGoogle(credential())
    assertTrue(result.exceptionOrNull() is AuthException.Network)
    assertSame(failure, result.exceptionOrNull()?.cause)
  }

  @Test
  fun rejectedFirebaseCredentialIsClassifiedAndPreservesCause() = runTest {
    val failure =
        FirebaseAuthInvalidCredentialsException("ERROR_INVALID_CREDENTIAL", "invalid token")
    `when`(auth.signInWithCredential(firebaseCredential)).thenReturn(Tasks.forException(failure))
    val result = repository.signInWithGoogle(credential())
    assertTrue(result.exceptionOrNull() is AuthException.InvalidCredential)
    assertSame(failure, result.exceptionOrNull()?.cause)
  }

  @Test
  fun malformedGoogleCredentialIsClassifiedWithoutContactingFirebase() = runTest {
    val failure = GoogleIdTokenParsingException(IllegalArgumentException("invalid credential data"))
    val parsingHelper =
        object : GoogleSignInHelper by helper {
          override fun extractIdTokenCredential(bundle: Bundle): GoogleIdTokenCredential =
              throw failure
        }
    val result = AuthRepositoryFirebase(auth, parsingHelper).signInWithGoogle(credential())
    assertTrue(result.exceptionOrNull() is AuthException.InvalidCredential)
    assertSame(failure, result.exceptionOrNull()?.cause)
    verifyNoInteractions(auth)
  }

  @Test
  fun coroutineCancellationIsPropagated() = runTest {
    `when`(auth.signInWithCredential(firebaseCredential))
        .thenThrow(CancellationException("cancelled"))
    try {
      val signInResult = repository.signInWithGoogle(credential())
      assertTrue(signInResult.exceptionOrNull()?.message, signInResult.isSuccess)
      fail("Cancellation must propagate")
    } catch (_: CancellationException) {
      // Cancellation must not be turned into an authentication failure.
    }
  }

  @Test
  fun authObservationEmitsCurrentAccountSignOutAndAccountChanges() = runTest {
    var currentAccount: FirebaseUser? = firebaseUser()
    lateinit var listener: FirebaseAuth.AuthStateListener
    `when`(auth.currentUser).thenAnswer { currentAccount }
    doAnswer {
          listener = it.getArgument(0)
          listener.onAuthStateChanged(auth)
          null
        }
        .`when`(auth)
        .addAuthStateListener(any(FirebaseAuth.AuthStateListener::class.java))
    val observed = mutableListOf<AuthenticatedUser?>()
    val job = backgroundScope.launch { repository.observeCurrentUser().toList(observed) }
    runCurrent()
    assertEquals(listOf(expectedUser), observed)

    currentAccount = null
    listener.onAuthStateChanged(auth)
    runCurrent()
    assertEquals(listOf(expectedUser, null), observed)

    val other = mock(FirebaseUser::class.java)
    `when`(other.uid).thenReturn("other")
    currentAccount = other
    listener.onAuthStateChanged(auth)
    runCurrent()
    assertEquals(listOf(expectedUser, null, AuthenticatedUser("other", null, null, null)), observed)

    job.cancelAndJoin()
    verify(auth).removeAuthStateListener(listener)
  }

  @Test
  fun signedOutAuthObservationEmitsNullAndReleasesListenerWhenCollectionEnds() = runTest {
    lateinit var listener: FirebaseAuth.AuthStateListener
    doAnswer {
          listener = it.getArgument(0)
          listener.onAuthStateChanged(auth)
          null
        }
        .`when`(auth)
        .addAuthStateListener(any(FirebaseAuth.AuthStateListener::class.java))

    assertNull(repository.observeCurrentUser().first())

    verify(auth).removeAuthStateListener(listener)
  }

  @Test
  fun currentUserReturnsAccountInformation() {
    val user = firebaseUser()
    `when`(auth.currentUser).thenReturn(user)
    assertEquals(expectedUser, repository.getCurrentUser())
  }

  @Test
  fun currentUserIsNullWhenSignedOut() {
    assertNull(repository.getCurrentUser())
  }

  @Test
  fun missingOptionalProfileFieldsRemainNull() = runTest {
    val user = mock(FirebaseUser::class.java)
    `when`(user.uid).thenReturn("user-id")
    val result = mock(AuthResult::class.java)
    `when`(result.user).thenReturn(user)
    `when`(auth.signInWithCredential(firebaseCredential)).thenReturn(Tasks.forResult(result))
    `when`(auth.currentUser).thenReturn(user)
    val expected = AuthenticatedUser("user-id", null, null, null)
    assertEquals(expected, repository.signInWithGoogle(credential()).getOrThrow())
    assertEquals(expected, repository.getCurrentUser())
  }

  @Test
  fun signOutClearsFirebaseSession() {
    assertTrue(repository.signOut().isSuccess)
    verify(auth).signOut()
  }

  @Test
  fun signOutFailureIsReturned() {
    val failure = IllegalStateException("failed")
    doThrow(failure).`when`(auth).signOut()
    val result = repository.signOut()
    assertTrue(result.isFailure)
    assertSame(failure, result.exceptionOrNull()?.cause)
  }
}
