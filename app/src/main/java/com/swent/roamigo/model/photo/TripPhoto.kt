// Implemented with assistance from Claude (Anthropic) and OpenAI Codex.
package com.swent.roamigo.model.photo

/**
 * A photo from a trip's gallery, whoever took it. It may be awaiting server confirmation.
 *
 * @param id identifies the photo.
 * @param uploadedBy the user who took it.
 * @param takenAtMillis when it was taken, in epoch milliseconds.
 * @param position where it was taken, or null if the position was not available. One value, so a
 *   position with only one coordinate cannot exist.
 * @param image the photo as a JPEG, already shrunk for upload.
 */
class TripPhoto(
    val id: String,
    val uploadedBy: String,
    val takenAtMillis: Long,
    val position: PhotoCoordinates?,
    val image: ByteArray,
) {
  // The image is left out: the rules make a photo immutable once written, and comparing up to 50
  // images byte by byte on every new state would be slow on the main thread.
  override fun equals(other: Any?): Boolean =
      other is TripPhoto &&
          id == other.id &&
          uploadedBy == other.uploadedBy &&
          takenAtMillis == other.takenAtMillis &&
          position == other.position

  override fun hashCode(): Int = 31 * id.hashCode() + takenAtMillis.hashCode()
}
