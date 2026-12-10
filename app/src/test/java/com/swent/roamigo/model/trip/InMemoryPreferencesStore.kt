package com.swent.roamigo.model.trip

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** In-memory preferences store whose reads and writes can be made to fail. */
internal class InMemoryPreferencesStore : DataStore<Preferences> {
  private val values = MutableStateFlow(emptyPreferences())
  private val mutex = Mutex()
  var failReads = false
  var failWrites = false

  override val data = flow {
    if (failReads) throw IOException("Could not read preferences")
    emitAll(values)
  }

  override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
      mutex.withLock {
        if (failWrites) throw IOException("Could not write preferences")
        transform(values.value).also { values.value = it }
      }
}
