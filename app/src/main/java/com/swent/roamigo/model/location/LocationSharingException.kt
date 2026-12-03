// Implemented with assistance from Claude (Anthropic).
package com.swent.roamigo.model.location

/**
 * Thrown when sharing or observing trip locations fails, e.g. because the user is not a trip
 * member, the device is offline or no position is available. Keeps callers independent of the
 * backend.
 */
open class LocationSharingException(message: String, cause: Throwable? = null) :
    Exception(message, cause)

/**
 * Thrown when sharing cannot start because location is turned off on the device. Unlike the other
 * failures, the user can fix it from the system settings, so the UI tells it apart.
 */
class LocationDisabledException : LocationSharingException("Location is turned off on the device")
