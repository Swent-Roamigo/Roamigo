// Implemented with assistance from Claude (Anthropic).
package com.swent.roamigo.model.location

/** A position of the device with its accuracy in meters, when the system reports one. */
data class DeviceLocation(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float? = null,
    val timestampMillis: Long? = null,
)
