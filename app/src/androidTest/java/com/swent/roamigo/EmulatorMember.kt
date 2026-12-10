// AI assistance was used for implementation support.
package com.swent.roamigo

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.swent.roamigo.model.friends.FriendRepositoryFirestore
import com.swent.roamigo.model.trip.TripRepositoryFirestore
import com.swent.roamigo.model.trip.inviting.EmulatorCallableInvoker
import com.swent.roamigo.model.trip.inviting.TripInvitationService
import com.swent.roamigo.model.trip.inviting.TripInvitationServiceFunctions
import com.swent.roamigo.model.users.UserRepositoryFirestore
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/**
 * One person of an end-to-end journey: an account signed in to the Auth emulator on its own named
 * Firebase app, with the app's real repositories on top of the Firestore and Functions emulators. A
 * journey drives one member through the UI and uses another as the teammate whose actions the first
 * one reacts to, so every rule and function in between is the real one.
 *
 * Each member has a profile named [displayName], which is how a teammate shows up on screen.
 */
internal class EmulatorMember
private constructor(
    val app: FirebaseApp,
    val auth: FirebaseAuth,
    val db: FirebaseFirestore,
    val uid: String,
    val displayName: String,
) {
  val trips = TripRepositoryFirestore(db) { auth.currentUser?.uid }
  val friends = FriendRepositoryFirestore(db, auth)
  val users = UserRepositoryFirestore(db, auth) {}
  val invitations: TripInvitationService =
      TripInvitationServiceFunctions(
          currentUser = { auth.currentUser },
          invoker = EmulatorCallableInvoker(auth),
      )

  /** Releases the Firebase app, so that the next test starts from a clean one. */
  fun close() = runBlocking {
    try {
      withTimeout(10_000.milliseconds) { db.terminate().await() }
    } finally {
      app.delete()
    }
  }

  companion object {
    /**
     * Signs a new anonymous account in, as an emulator session stands in for Google Sign-In, and
     * publishes its profile the way the app does after sign-in.
     */
    suspend fun signIn(context: Context, label: String, displayName: String): EmulatorMember {
      val app = FirebaseEmulators.newApp(context, "$label-${UUID.randomUUID()}")
      val auth = FirebaseEmulators.auth(app)
      val db = FirebaseEmulators.firestore(app)
      // Nobody can close a member that was never returned, so a failed set-up releases the app
      // here.
      try {
        val uid = requireNotNull(auth.signInAnonymously().await().user).uid
        withContext(Dispatchers.IO) {
          FirebaseEmulators.updateAsAdmin(
              "users/$uid",
              JSONObject()
                  .put("uid", JSONObject().put("stringValue", uid))
                  .put("displayName", JSONObject().put("stringValue", displayName))
                  .put("nameKey", JSONObject().put("stringValue", displayName.lowercase())),
          )
        }
        return EmulatorMember(app, auth, db, uid, displayName)
      } catch (failure: Throwable) {
        runCatching { withTimeout(10_000.milliseconds) { db.terminate().await() } }
        app.delete()
        throw failure
      }
    }
  }
}
