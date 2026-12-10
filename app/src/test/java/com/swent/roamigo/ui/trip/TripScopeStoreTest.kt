// Implemented with assistance from OpenAI Codex.
package com.swent.roamigo.ui.trip

import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.swent.roamigo.model.authentication.AuthenticatedUser
import com.swent.roamigo.model.authentication.FakeAuthRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TripScopeStoreTest {
  private val dispatcher = StandardTestDispatcher()
  private val account = AuthenticatedUser("member", "Member", null, null)
  private val auth = FakeAuthRepository(account, initiallySignedIn = true)
  private val entry =
      object : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
      }

  @Before fun setUp() = Dispatchers.setMain(dispatcher)

  @After
  fun tearDown() {
    entry.viewModelStore.clear()
    Dispatchers.resetMain()
  }

  @Test
  fun signingOutClearsTheChildEvenWhenTheSameAccountSignsBackIn() =
      runTest(dispatcher) {
        val factory = TripScopeStore.factory(auth)
        val holder = ViewModelProvider.create(entry, factory)[TripScopeStore::class]
        val owner = holder.ownerFor("trip", entry)
        val child = childIn(owner)
        assertSame(CreationExtras.Empty, owner.defaultViewModelCreationExtras)

        auth.setCurrentAccount(AuthenticatedUser("member", "New name", null, null))
        runCurrent()
        assertSame(owner, holder.ownerFor("trip", entry))
        assertEquals(0, child.cleared)

        auth.signOut()
        runCurrent()
        assertNull(holder.session.value.userId)
        assertEquals(1, child.cleared)
        assertThrows(IllegalStateException::class.java) { holder.ownerFor("trip", entry) }

        auth.setCurrentAccount(account)
        runCurrent()
        val signedBackIn = holder.ownerFor("trip", entry)
        assertNotEquals(owner.saveKey, signedBackIn.saveKey)
        val replacement = childIn(signedBackIn)

        entry.viewModelStore.clear()
        assertEquals(1, replacement.cleared)
        assertEquals(1, child.cleared)
      }

  @Test
  fun changingTripClearsTheOldChildAndForwardsTheEntryCreationExtras() =
      runTest(dispatcher) {
        val factory = TripScopeStore.factory(auth)
        val holder = ViewModelProvider.create(entry, factory)[TripScopeStore::class]
        val key = CreationExtras.Key<String>()
        val extras = MutableCreationExtras().apply { set(key, "entry metadata") }
        val navigationOwner =
            object : ViewModelStoreOwner by entry, HasDefaultViewModelProviderFactory {
              override val defaultViewModelCreationExtras = extras
            }

        val first = childIn(holder.ownerFor("first", navigationOwner))
        val secondOwner = holder.ownerFor("second", navigationOwner)
        assertEquals(1, first.cleared)
        assertSame(extras, secondOwner.defaultViewModelCreationExtras)
        val second =
            ViewModelProvider.create(
                    secondOwner,
                    viewModelFactory { initializer { Child(this[key]) } },
                )[Child::class]
        assertEquals("entry metadata", second.metadata)
      }

  private fun childIn(owner: ViewModelStoreOwner): Child =
      ViewModelProvider.create(owner, viewModelFactory { initializer { Child() } })[Child::class]

  private class Child(val metadata: String? = null) : ViewModel() {
    var cleared = 0
      private set

    override fun onCleared() {
      cleared++
    }
  }
}
