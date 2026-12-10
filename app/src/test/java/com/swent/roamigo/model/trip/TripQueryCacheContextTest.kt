// AI assistance was used for test development.
package com.swent.roamigo.model.trip

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TripQueryCacheContextTest {
  @Test
  fun applicationCacheCanReadAPlanRefreshWrittenByAnotherInstance() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val refresh = Instant.parse("2026-12-08T10:00:00Z")
    val writer = TripQueryCache(context)
    writer.recordPlanRefresh("owner", "lisbon", refresh, itineraryEmpty = true)

    val reader = TripQueryCache(context)
    assertEquals(refresh, reader.lastConfirmedPlanRefresh("owner", "lisbon"))
    assertTrue(reader.wasConfirmedEmpty("owner", TripReadQuery.Activities("lisbon")))
  }
}
