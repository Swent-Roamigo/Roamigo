// AI assistance was used for implementation support.
package com.swent.roamigo.model.notification

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** In-memory inbox with optional scripted snapshots for observation and write tests. */
internal class FakeNotificationRepository(
    initial: List<Notification> = emptyList(),
    private val inboxUpdates: Flow<List<Notification>>? = null,
) : NotificationRepository {
  val entries = MutableStateFlow(initial)
  private val readCalls = MutableStateFlow(emptyList<String>())
  val writes: List<String>
    get() = readCalls.value

  var onMarkRead: suspend (String) -> Unit = { notificationId ->
    entries.update { current ->
      check(current.any { it.uid == notificationId }) { "No test notification with that ID" }
      current.map { if (it.uid == notificationId) it.copy(isRead = true) else it }
    }
  }

  override fun observeNotifications(): Flow<List<Notification>> = inboxUpdates ?: entries

  override fun observeUnreadCount(): Flow<Int> =
      observeNotifications().map { notifications -> notifications.count { !it.isRead } }

  override suspend fun markAsRead(notificationId: String) {
    readCalls.update { it + notificationId }
    onMarkRead(notificationId)
  }
}
