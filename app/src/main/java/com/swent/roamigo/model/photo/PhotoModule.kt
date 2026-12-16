// Implemented with assistance from Claude (Anthropic).
package com.swent.roamigo.model.photo

import android.content.Context
import androidx.work.WorkManager
import androidx.work.await
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.firestore
import com.swent.roamigo.model.sync.SentWorkLog
import java.io.File

/**
 * The photo pipeline, built once per app process. It lives outside any screen because WorkManager
 * needs the [syncer] to upload photos while no screen is open.
 *
 * @param sent counts the photos the server confirmed, for the trip screen.
 * @param currentUserId the signed-in user, or null.
 */
class PhotoModule(
    context: Context,
    sent: SentWorkLog,
    firestore: () -> FirebaseFirestore = { Firebase.firestore },
    currentUserId: () -> String? = { Firebase.auth.currentUser?.uid },
) {
  private val appContext = context.applicationContext
  private val files = PhotoFileStore(File(appContext.filesDir, PHOTO_DIRECTORY))
  /** The photos waiting on this device, which the trip header counts. */
  internal val queue: PhotoQueue = DataStorePhotoQueue(appContext)

  val syncer =
      PhotoSyncer(queue, files, PhotoUploaderFirestore(firestore = firestore), currentUserId, sent)
  // WorkManager starts only when a photo is saved or a sync is scheduled, not with the app.
  val scheduler: PhotoScheduler = PhotoSchedulerWorkManager { WorkManager.getInstance(appContext) }
  val repository: PhotoRepository =
      DefaultPhotoRepository(
          queue = queue,
          files = files,
          scheduler = scheduler,
          gallery = PhotoGalleryFirestore(firestore = firestore),
          currentUserId = currentUserId,
      )

  /**
   * Cancels the scheduled upload work, for example on sign-out. An upload that is already running
   * may still reach the server.
   */
  internal suspend fun cancelSync() {
    // This records cancellation; an already-running worker may still reach its uploader.
    WorkManager.getInstance(appContext)
        .cancelUniqueWork(PhotoSchedulerWorkManager.WORK_NAME)
        .await()
  }

  companion object {
    const val PHOTO_DIRECTORY = "pending-photos"
  }
}
