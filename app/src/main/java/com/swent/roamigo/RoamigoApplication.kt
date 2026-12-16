// AI assistance was used for implementation support.
// Author : Constantin Dunoyer de Segonzac
// Co-author : ChatGPT-Codex
package com.swent.roamigo

import android.app.Application
import androidx.work.Configuration
import androidx.work.DelegatingWorkerFactory
import androidx.work.WorkManager
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.util.DebugLogger
import com.swent.roamigo.model.authentication.AccountSignOut
import com.swent.roamigo.model.authentication.AuthRepositoryFirebase
import com.swent.roamigo.model.authentication.FirestoreSession
import com.swent.roamigo.model.connectivity.DefaultConnectivityRepository
import com.swent.roamigo.model.destination.CachingDestinationRepository
import com.swent.roamigo.model.destination.DestinationRepository
import com.swent.roamigo.model.destination.FileDestinationPhotoStore
import com.swent.roamigo.model.destination.OnlineDestinationRepository
import com.swent.roamigo.model.location.DefaultLocationRepository
import com.swent.roamigo.model.location.LocationRepository
import com.swent.roamigo.model.network.ROAMIGO_USER_AGENT
import com.swent.roamigo.model.photo.PhotoModule
import com.swent.roamigo.model.photo.PhotoSyncWorkerFactory
import com.swent.roamigo.model.place.MapboxPlaceRepository
import com.swent.roamigo.model.place.PlacePhotoRepository
import com.swent.roamigo.model.place.PlaceRepository
import com.swent.roamigo.model.place.PopularPlaceRepository
import com.swent.roamigo.model.place.WikipediaPlacePhotoRepository
import com.swent.roamigo.model.place.WikipediaPopularPlaceRepository
import com.swent.roamigo.model.sync.DefaultTripSyncRepository
import com.swent.roamigo.model.sync.SentWorkLog
import com.swent.roamigo.model.sync.TripSyncRepository
import com.swent.roamigo.model.sync.WorkManagerSyncWorkMonitor
import com.swent.roamigo.model.trip.TripQueryCache
import com.swent.roamigo.model.trip.activity.ActivityCreationQueue
import com.swent.roamigo.model.trip.activity.ActivityCreationSync
import com.swent.roamigo.model.trip.activity.ActivityCreationWork
import com.swent.roamigo.model.trip.activity.ActivityCreationWorkerFactory
import com.swent.roamigo.model.trip.activity.ActivityRepositoryFirestore
import com.swent.roamigo.model.weather.CachingWeatherRepository
import com.swent.roamigo.model.weather.DataStoreWeatherCache
import com.swent.roamigo.model.weather.OpenMeteoWeatherRepository
import com.swent.roamigo.model.weather.WeatherRepository
import okhttp3.OkHttpClient

/**
 * Owns what must exist once for the whole app: the Firestore session, the repositories every screen
 * shares and the WorkManager setup of the background syncs.
 */
class RoamigoApplication : Application(), ImageLoaderFactory, Configuration.Provider {
  // One instance for the whole app, as the repository requires.
  val locationRepository: LocationRepository by lazy { DefaultLocationRepository(this) }

  // Shared by picker callers because Search Box keeps a provider session.
  val placeRepository: PlaceRepository by lazy { MapboxPlaceRepository() }

  // One instance, so that the photos found for places are remembered across screens.
  val placePhotoRepository: PlacePhotoRepository by lazy { WikipediaPlacePhotoRepository() }

  val popularPlaceRepository: PopularPlaceRepository by lazy { WikipediaPopularPlaceRepository() }

  // One cache for the whole app, so that recreating the activity never builds a second one.
  val destinationRepository: DestinationRepository by lazy {
    CachingDestinationRepository(
        OnlineDestinationRepository(),
        FileDestinationPhotoStore(cacheDir.resolve("destination_photo_lookups")),
    )
  }

  // One instance, so that recreating the activity never rebuilds the client or the cache.
  val weatherRepository: WeatherRepository by lazy {
    CachingWeatherRepository(OpenMeteoWeatherRepository(), DataStoreWeatherCache(this))
  }

  // What the background syncs sent, until the trip screen confirms it to the user.
  private val sentWorkLog = SentWorkLog()

  // Outside any screen, because the uploads run in the background.
  val photos: PhotoModule by lazy {
    PhotoModule(this, sentWorkLog, firestore = firestoreSession::requireDatabase)
  }

  internal val firestoreSession by lazy { FirestoreSession() }

  internal val authRepository by lazy {
    AuthRepositoryFirebase(canSignIn = { !firestoreSession.isResetting })
  }

  internal val tripQueryCache by lazy {
    TripQueryCache(this) { uid ->
      !firestoreSession.isResetting && authRepository.getCurrentUser()?.uid == uid
    }
  }

  internal val connectivityRepository by lazy { DefaultConnectivityRepository(this) }
  internal val activityCreationQueue by lazy { ActivityCreationQueue(this) }
  internal val activityCreationWork by lazy {
    ActivityCreationWork { WorkManager.getInstance(this) }
  }

  // Reads the same queues and jobs as the background syncs, for the trip header.
  internal val tripSyncRepository: TripSyncRepository by lazy {
    DefaultTripSyncRepository(
        activities = activityCreationQueue,
        photos = photos.queue,
        connectivity = connectivityRepository,
        work = WorkManagerSyncWorkMonitor { WorkManager.getInstance(this) },
        currentUserId = ::activeUserId,
        sent = sentWorkLog,
    )
  }

  /**
   * The signed-in user's ID, or `null` when nobody is signed in or the Firestore session is
   * closing, so background work never writes for an account that has left.
   */
  internal fun activeUserId(): String? =
      if (firestoreSession.isResetting) null else authRepository.getCurrentUser()?.uid

  private val activityCreationSync by lazy {
    ActivityCreationSync(
        queue = activityCreationQueue,
        remote = { owner ->
          ActivityRepositoryFirestore(
              firestoreSession.requireDatabase(),
              tripQueryCache,
          ) {
            activeUserId()?.takeIf { it == owner }
          }
        },
        currentUserId = ::activeUserId,
        sent = sentWorkLog,
    )
  }

  internal val accountSignOut = AccountSignOut { signOut ->
    val owner = activeUserId()
    firestoreSession.reset(
        beforeReset = {
          photos.cancelSync()
          if (owner != null) activityCreationWork.cancel(owner)
        },
        clearMetadata = { tripQueryCache.clear() },
        signOut = signOut,
    )
  }

  override val workManagerConfiguration: Configuration
    get() =
        Configuration.Builder()
            .setWorkerFactory(
                DelegatingWorkerFactory().apply {
                  addFactory(PhotoSyncWorkerFactory { photos.syncer })
                  addFactory(ActivityCreationWorkerFactory { activityCreationSync })
                }
            )
            .build()

  override fun newImageLoader(): ImageLoader =
      ImageLoader.Builder(this)
          .okHttpClient(::destinationImageHttpClient)
          .logger(if (BuildConfig.DEBUG) DebugLogger() else null)
          .diskCache {
            DiskCache.Builder()
                .directory(cacheDir.resolve(DESTINATION_IMAGE_CACHE_DIRECTORY))
                .maxSizeBytes(MAX_IMAGE_CACHE_BYTES)
                .build()
          }
          .build()

  /**
   * The HTTP client that loads destination photos. It sends the app's `User-Agent`, which Wikimedia
   * requires.
   */
  internal fun destinationImageHttpClient(): OkHttpClient =
      OkHttpClient.Builder()
          .addInterceptor { chain ->
            chain.proceed(
                chain.request().newBuilder().header("User-Agent", ROAMIGO_USER_AGENT).build()
            )
          }
          .build()

  companion object {
    private const val MAX_IMAGE_CACHE_BYTES = 50L * 1024 * 1024
    private const val DESTINATION_IMAGE_CACHE_DIRECTORY = "destination-images"
  }
}
