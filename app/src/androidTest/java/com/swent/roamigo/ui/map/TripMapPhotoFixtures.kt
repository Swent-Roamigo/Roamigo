package com.swent.roamigo.ui.map

import com.swent.roamigo.model.photo.PhotoCoordinates
import com.swent.roamigo.model.photo.TripPhoto

/** A photo by alex, taken at the Lisbon test position. */
internal fun lisbonPhoto(id: String, takenAtMillis: Long) =
    TripPhoto(
        id,
        "alex",
        takenAtMillis,
        PhotoCoordinates(LISBON_LATITUDE, LISBON_LONGITUDE),
        byteArrayOf(1, 2, 3),
    )
