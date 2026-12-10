// Implemented with assistance from Claude (Anthropic).
package com.swent.roamigo.model.location

import kotlin.time.Duration
import kotlinx.coroutines.flow.Flow

/** Gives access to the device's location. Asking the user for the permission is the UI's job. */
interface LocationRepository {
  /**
   * Whether the app currently holds a location permission (fine or coarse). The permission itself
   * is requested by the UI; this lets the app check the result.
   */
  fun hasLocationPermission(): Boolean

  /**
   * One-shot position of this device.
   *
   * @return the current location, or null if unavailable or permission is denied.
   */
  suspend fun getCurrentLocation(): DeviceLocation?

  /**
   * Most recent known position of this device, read without waiting for a new fix. It may come from
   * an earlier [getCurrentLocation] call, e.g. by the trip map or location sharing, or from a fix
   * the system already has. It is meant for callers that cannot wait for a new fix, and may be less
   * precise or older than one.
   *
   * Safe to call from the main thread.
   *
   * @param maxAge how old the position may be, measured with the device clock against
   *   [DeviceLocation.timestampMillis]. A position without a timestamp is never returned, since its
   *   age is unknown.
   * @return the newest known position no older than [maxAge], or null if the location permission is
   *   not granted, no position is known, or the newest one is too old.
   */
  fun lastKnownLocation(maxAge: Duration): DeviceLocation?

  /**
   * Opts the current user in to location sharing for a trip and publishes their current position.
   * While sharing is on, the position is updated periodically. Sharing is off by default and only
   * starts when this function is called. It stops by itself if the user loses access to the trip.
   *
   * @param tripId identifier of the trip to share the location with.
   * @throws IllegalStateException if location permission is missing or no user is signed in.
   * @throws LocationDisabledException if location is turned off on the device.
   * @throws LocationSharingException if the first position could not be published.
   */
  suspend fun startSharing(tripId: String)

  /**
   * Stops publishing the current user's position for a trip. Once stopped, the user no longer
   * appears in other members' [observeMemberLocations] flow.
   *
   * @param tripId identifier of the trip to stop sharing the location with.
   * @throws LocationSharingException if the shared position could not be removed.
   */
  suspend fun stopSharing(tripId: String)

  /**
   * Stops every location sharing of the current user, including positions left published by a
   * previous app process. Call it before signing out: the user can no longer remove their positions
   * afterwards, so they would stay visible to trip members until the server removes them as stale.
   *
   * @throws LocationSharingException if a shared position could not be removed. Every sharing is
   *   stopped anyway.
   */
  suspend fun stopAllSharing()

  /**
   * Resumes the current user's location sharing that was still on when the app process last ended,
   * e.g. because the system killed it. Trips whose sharing cannot be resumed are stopped instead,
   * so that no position stays published without [isSharing] reporting it. It does nothing while
   * signed out. It may take several seconds, so it must not run on a path the UI waits for.
   *
   * Called only by [LocationSharingRestorer], and only started while the app is in the foreground:
   * once the app starts with a user signed in, or after a later sign-in. Restored trips may still
   * complete after the app UI closes, but resuming while the app is in the background would need a
   * foreground service.
   */
  suspend fun restoreSharing()

  /**
   * Streams the locations of the trip members currently sharing their position. A new list is
   * emitted whenever a member moves, starts sharing or stops sharing. The current user is excluded,
   * since their own position comes from [getCurrentLocation]. Observing does not require this
   * device to hold a location permission.
   *
   * @param tripId identifier of the trip whose member locations are observed.
   * @return a flow of the sharing members' locations, each with its last-update timestamp. It fails
   *   with a [LocationSharingException] if the locations cannot be read.
   */
  fun observeMemberLocations(tripId: String): Flow<List<MemberLocation>>

  /**
   * Streams whether the current user is sharing their location for a trip, so the UI can show a
   * persistent sharing indicator.
   *
   * @param tripId identifier of the trip.
   * @return a flow emitting true while sharing is on, false otherwise.
   */
  fun isSharing(tripId: String): Flow<Boolean>
}
