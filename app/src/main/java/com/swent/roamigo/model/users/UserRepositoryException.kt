// AI assistance was used for implementation support and code review.
package com.swent.roamigo.model.users

/** Why a request about users failed. */
sealed class UserRepositoryException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {

  /** Nobody is signed in. */
  class NotAuthenticated(cause: Throwable? = null) :
      UserRepositoryException("Authentication required", cause)

  /** The directory refused the request. */
  class PermissionDenied(cause: Throwable? = null) :
      UserRepositoryException("Directory access denied", cause)

  /** The directory could not be reached. */
  class Network(cause: Throwable? = null) : UserRepositoryException("Directory unavailable", cause)

  /** The directory returned data that is not valid. */
  class InvalidData(cause: Throwable? = null) :
      UserRepositoryException("Invalid directory data", cause)

  /** The email address belongs to another account. */
  class Conflict(cause: Throwable? = null) :
      UserRepositoryException("Email index belongs to another account", cause)

  /** The operation failed for another reason. */
  class Unknown(cause: Throwable? = null) :
      UserRepositoryException("Directory operation failed", cause)
}
