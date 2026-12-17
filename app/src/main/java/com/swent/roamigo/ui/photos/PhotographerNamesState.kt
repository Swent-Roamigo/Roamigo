// AI assistance was used for implementation support.
package com.swent.roamigo.ui.photos

/**
 * How far the members' display names, used to credit photos, have been read. It decides what a
 * photo shows when its uploader's name is missing.
 */
enum class PhotographerNamesState {
  /** The names are still being read, so a missing one may yet arrive. */
  LOADING,

  /** The names were read, so a missing one belongs to an uploader without a public profile. */
  LOADED,

  /** The names could not be read, e.g. offline, so a missing one says nothing about a profile. */
  UNAVAILABLE,
}
