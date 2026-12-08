// Implemented with assistance from Claude (Anthropic).
package com.swent.roamigo.ui.photos

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.swent.roamigo.model.photo.PhotoUploadStatus
import com.swent.roamigo.model.photo.pendingPhoto
import com.swent.roamigo.model.photo.tripPhoto
import com.swent.roamigo.resources.C
import com.swent.roamigo.ui.theme.RoamigoTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhotosScreenTest {
  @get:Rule val composeRule = createComposeRule()

  private val taps = mutableListOf<String>()

  private fun show(state: PhotosUiState, readOnly: Boolean = false, memberCount: Int? = null) {
    composeRule.setContent {
      RoamigoTheme {
        PhotosScreen(
            state = state,
            tripName = "Lisbon & Porto",
            fileOf = { File("/nowhere/${it.fileName}") },
            onTakePhotoClick = { taps += "take" },
            onRetryClick = { taps += "retry $it" },
            onRetryAllClick = { taps += "retry all" },
            onPendingRetryClick = { taps += "pending retry" },
            onPhotoClick = { taps += "photo $it" },
            onGalleryRetryClick = { taps += "gallery retry" },
            memberCount = memberCount,
            readOnly = readOnly,
        )
      }
    }
  }

  private fun waiting(count: Int, status: PhotoUploadStatus = PhotoUploadStatus.WAITING) =
      List(count) { pendingPhoto("p$it", status = status) }

  private fun bannerText(text: String) {
    composeRule.onNodeWithTag(C.Tag.photos_banner).assertTextContains(text, substring = true)
  }

  private fun noBanner() {
    composeRule.onNodeWithTag(C.Tag.photos_banner).assertDoesNotExist()
  }

  @Test
  fun showsTheTitleAndTheTripName() {
    show(PhotosUiState())

    composeRule.onNodeWithTag(C.Tag.photos_screen).assertIsDisplayed()
  }

  @Test
  fun explainsAnEmptyListAndShowsNoBannerOnline() {
    show(PhotosUiState(isOnline = true))

    composeRule.onNodeWithTag(C.Tag.photos_empty).assertIsDisplayed()
    noBanner()
  }

  @Test
  fun saysPhotosAreKeptOnThePhoneWhenOfflineWithNothingWaiting() {
    show(PhotosUiState(isOnline = false))

    bannerText("You’re offline")
    composeRule.onNodeWithTag(C.Tag.photos_empty).assertIsDisplayed()
  }

  @Test
  fun countsOnePhotoWaitingForAConnection() {
    show(PhotosUiState(isOnline = false, photos = waiting(1)))

    bannerText("1 photo saved on this phone · waiting for a connection")
  }

  @Test
  fun countsSeveralPhotosWaitingForAConnection() {
    show(PhotosUiState(isOnline = false, photos = waiting(3)))

    bannerText("3 photos saved on this phone · waiting for a connection")
  }

  @Test
  fun countsPhotosWaitingToUploadOnline() {
    show(PhotosUiState(isOnline = true, photos = waiting(2)))

    bannerText("2 photos waiting to upload")
    composeRule.onNodeWithTag(C.Tag.photos_progress).assertDoesNotExist()
  }

  @Test
  fun showsProgressWhileUploading() {
    show(
        PhotosUiState(
            isOnline = true,
            photos = waiting(1, PhotoUploadStatus.UPLOADING) + waiting(1).map { it.copy(id = "z") },
        )
    )

    bannerText("Uploading 2 photos…")
    composeRule.onNodeWithTag(C.Tag.photos_progress).assertIsDisplayed()
  }

  @Test
  fun doesNotCountFailedPhotosAsWaiting() {
    show(
        PhotosUiState(
            photos = waiting(1, PhotoUploadStatus.FAILED) + waiting(1).map { it.copy(id = "z") }
        )
    )

    bannerText("1 photo waiting to upload")
  }

  @Test
  fun showsNoBannerWhenOnlyFailedPhotosRemain() {
    show(PhotosUiState(photos = waiting(2, PhotoUploadStatus.FAILED)))

    noBanner()
  }

  @Test
  fun summarisesFailedPhotosAndRetriesThemAllAtOnce() {
    show(PhotosUiState(photos = waiting(2, PhotoUploadStatus.FAILED)))

    composeRule.onNodeWithTag(C.Tag.photos_failed_banner).assertIsDisplayed()
    composeRule.onNodeWithText("2 photos didn't upload").assertIsDisplayed()
    composeRule
        .onNodeWithText("No connection. We'll retry when you're back online.")
        .assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.photos_retry_all).performClick()

    // One call for all of them, so the ViewModel can report a failure once.
    composeRule.runOnIdle { assertEquals(listOf("retry all"), taps) }
  }

  @Test
  fun explainsTheAutomaticRetryWhileOffline() {
    show(PhotosUiState(isOnline = false, photos = waiting(1, PhotoUploadStatus.FAILED)))
    composeRule.onNodeWithText("1 photo didn't upload").assertIsDisplayed()
    composeRule
        .onNodeWithText("No connection. We'll retry when you're back online.")
        .assertIsDisplayed()
  }

  @Test
  fun showsNoFailureSummaryWhenNothingFailed() {
    show(PhotosUiState(photos = waiting(1)))
    composeRule.onNodeWithTag(C.Tag.photos_failed_banner).assertDoesNotExist()
  }

  @Test
  fun doesNotShowProgressWhenTheConnectionDropsMidUpload() {
    show(PhotosUiState(isOnline = false, photos = waiting(1, PhotoUploadStatus.UPLOADING)))

    bannerText("waiting for a connection")
    composeRule.onNodeWithTag(C.Tag.photos_progress).assertDoesNotExist()
  }

  @Test
  fun listsEachPhotoWithItsStatus() {
    val photos =
        listOf(
            pendingPhoto("w", status = PhotoUploadStatus.WAITING),
            pendingPhoto("u", status = PhotoUploadStatus.UPLOADING),
            pendingPhoto("f", status = PhotoUploadStatus.FAILED),
        )
    show(PhotosUiState(photos = photos))

    composeRule.onNodeWithTag(C.Tag.photos_empty).assertDoesNotExist()
    composeRule
        .onNodeWithTag(C.Tag.photos_status_prefix + "w")
        .assertTextContains("Waiting to upload", substring = true)
    composeRule
        .onNodeWithTag(C.Tag.photos_status_prefix + "u")
        .assertTextContains("Uploading", substring = true)
    composeRule
        .onNodeWithTag(C.Tag.photos_status_prefix + "f")
        .assertTextContains("Upload failed", substring = true)
  }

  @Test
  fun offersARetryOnlyForAFailedPhoto() {
    show(
        PhotosUiState(
            photos =
                listOf(
                    pendingPhoto("w", status = PhotoUploadStatus.WAITING),
                    pendingPhoto("f", status = PhotoUploadStatus.FAILED),
                )
        )
    )

    composeRule.onNodeWithTag(C.Tag.photos_retry_prefix + "w").assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.photos_retry_prefix + "f").performClick()

    assertEquals(listOf("retry f"), taps)
  }

  @Test
  fun takingAPhotoIsOneTapAway() {
    show(PhotosUiState())

    composeRule.onNodeWithTag(C.Tag.photos_take_photo).performClick()

    assertEquals(listOf("take"), taps)
  }

  @Test
  fun listsThePhotosTheTripHasWithWhoTookThem() {
    show(
        PhotosUiState(
            uploaded =
                listOf(tripPhoto("a", uploadedBy = "me"), tripPhoto("b", uploadedBy = "sam")),
            currentUserId = "me",
        )
    )

    composeRule.onNodeWithTag(C.Tag.photos_uploaded_title).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.photos_uploaded_prefix + "a").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.photos_uploaded_prefix + "b").assertIsDisplayed()
    composeRule.onNodeWithText("You ·", substring = true).assertIsDisplayed()
    composeRule.onNodeWithText("A member ·", substring = true).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.photos_empty).assertDoesNotExist()
  }

  @Test
  fun openingAnUploadedPhotoReportsItsId() {
    show(PhotosUiState(uploaded = listOf(tripPhoto("a"))))

    composeRule.onNodeWithTag(C.Tag.photos_uploaded_prefix + "a").performClick()

    assertEquals(listOf("photo a"), taps)
  }

  @Test
  fun showsWaitingPhotosAboveTheUploadedOnes() {
    show(
        PhotosUiState(
            photos = waiting(1),
            uploaded = listOf(tripPhoto("a")),
        )
    )

    composeRule.onNodeWithTag(C.Tag.photos_item_prefix + "p0").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.photos_uploaded_prefix + "a").assertIsDisplayed()
  }

  @Test
  fun hidesTheUploadedTitleWhenThereAreNoUploadedPhotos() {
    show(PhotosUiState(photos = waiting(1)))

    composeRule.onNodeWithTag(C.Tag.photos_uploaded_title).assertDoesNotExist()
  }

  @Test
  fun showsProgressInsteadOfTheEmptyStateWhileThePhotosAreLoading() {
    show(PhotosUiState(galleryLoading = true))

    composeRule.onNodeWithTag(C.Tag.photos_gallery_loading).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.photos_empty).assertDoesNotExist()
  }

  @Test
  fun showsProgressBelowThePhotosWaitingWhileTheUploadedOnesAreLoading() {
    show(PhotosUiState(photos = waiting(1), galleryLoading = true))

    composeRule.onNodeWithTag(C.Tag.photos_item_prefix + "p0").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.photos_gallery_loading).assertIsDisplayed()
  }

  @Test
  fun showsNoProgressOnceThePhotosAreRead() {
    show(PhotosUiState(uploaded = listOf(tripPhoto("a")), galleryLoading = false))

    composeRule.onNodeWithTag(C.Tag.photos_gallery_loading).assertDoesNotExist()
  }

  @Test
  fun saysThePhotosCouldNotBeReadAndOffersARetry() {
    show(PhotosUiState(galleryFailed = true))

    composeRule.onNodeWithTag(C.Tag.photos_gallery_error).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.photos_empty).assertDoesNotExist()
    composeRule.onNodeWithTag(C.Tag.photos_gallery_retry).performClick()

    assertEquals(listOf("gallery retry"), taps)
  }

  @Test
  fun saysTheWaitingPhotosCouldNotBeRead() {
    show(PhotosUiState(pendingFailed = true))

    composeRule.onNodeWithTag(C.Tag.photos_pending_error).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.photos_empty).assertDoesNotExist()
  }

  @Test
  fun offersToReadTheWaitingPhotosAgainAfterAnError() {
    show(PhotosUiState(pendingFailed = true))

    composeRule.onNodeWithTag(C.Tag.photos_pending_retry).performClick()

    composeRule.runOnIdle { assertEquals(listOf("pending retry"), taps) }
  }

  @Test
  fun keepsTheWaitingPhotosAndTheirRetryNextToTheErrorMessage() {
    show(PhotosUiState(pendingFailed = true, photos = waiting(1, PhotoUploadStatus.FAILED)))

    composeRule.onNodeWithTag(C.Tag.photos_pending_error).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.photos_failed_banner).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.photos_retry_all).assertIsDisplayed()
  }

  @Test
  fun showsNoWaitingPhotosErrorWhenTheyAreRead() {
    show(PhotosUiState())

    composeRule.onNodeWithTag(C.Tag.photos_pending_error).assertDoesNotExist()
  }

  @Test
  fun keepsThePhotosAlreadyReadWhenALaterReadFails() {
    show(PhotosUiState(uploaded = listOf(tripPhoto("a")), galleryFailed = true))

    composeRule.onNodeWithTag(C.Tag.photos_gallery_error).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.photos_uploaded_prefix + "a").assertIsDisplayed()
  }

  @Test
  fun readOnlyKeepsUploadedPhotosBrowsableAndHidesTheCamera() {
    show(PhotosUiState(uploaded = listOf(tripPhoto("archive"))), readOnly = true)

    composeRule.onNodeWithTag(C.Tag.photos_take_photo).assertDoesNotExist()
    composeRule
        .onNodeWithTag(C.Tag.photos_uploaded_prefix + "archive")
        .assertIsDisplayed()
        .performClick()

    assertEquals(listOf("photo archive"), taps)
  }

  @Test
  fun readOnlyKeepsWaitingAndFailedUploadsWithTheirRetry() {
    show(
        PhotosUiState(
            photos = waiting(1) + pendingPhoto("broken", status = PhotoUploadStatus.FAILED)
        ),
        readOnly = true,
    )

    composeRule.onNodeWithTag(C.Tag.photos_item_prefix + "p0").assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.photos_banner).assertIsDisplayed()
    composeRule.onNodeWithTag(C.Tag.photos_retry_prefix + "broken").performClick()
    composeRule.onNodeWithTag(C.Tag.photos_retry_all).performClick()

    assertEquals(listOf("retry broken", "retry all"), taps)
  }

  @Test
  fun readOnlyDoesNotOfferToSaveNewPhotosWhileOffline() {
    show(PhotosUiState(isOnline = false), readOnly = true)

    noBanner()
  }

  @Test
  fun showsThePhotoAndMemberCountsOnceThePhotosAreRead() {
    show(PhotosUiState(uploaded = listOf(tripPhoto("a"), tripPhoto("b"))), memberCount = 1)

    composeRule.onNodeWithTag(C.Tag.photos_summary).assertTextContains("2 photos · 1 person")
  }

  @Test
  fun hidesTheCountsWhileThePhotosAreUnknown() {
    show(PhotosUiState(galleryLoading = true), memberCount = 3)
    composeRule.onNodeWithTag(C.Tag.photos_summary).assertDoesNotExist()
  }

  @Test
  fun hidesTheCountsWhenThePhotosCouldNotBeRead() {
    show(PhotosUiState(uploaded = listOf(tripPhoto("a")), galleryFailed = true), memberCount = 3)
    composeRule.onNodeWithTag(C.Tag.photos_summary).assertDoesNotExist()
  }

  @Test
  fun hidesTheErrorWhenNothingFailed() {
    show(PhotosUiState(uploaded = listOf(tripPhoto("a"))))

    composeRule.onNodeWithTag(C.Tag.photos_gallery_error).assertDoesNotExist()
  }
}
