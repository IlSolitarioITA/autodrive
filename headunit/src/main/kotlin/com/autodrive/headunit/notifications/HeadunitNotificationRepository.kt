package com.autodrive.headunit.notifications

import com.autodrive.headunit.network.AutoDriveServer
import com.autodrive.protocol.AutoMessage
import com.autodrive.protocol.NotificationActionType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ActiveNotificationBanner(
    val event: AutoMessage.NotificationEvent,
    val shownAtMs: Long,
    val autoDismissMs: Long = HeadunitNotificationRepository.AUTO_DISMISS_MS,
)

data class HeadunitNotificationUiState(
    val activeBanner: ActiveNotificationBanner? = null,
    val recentNotifications: List<AutoMessage.NotificationEvent> = emptyList(),
)

class HeadunitNotificationRepository(
    private val server: AutoDriveServer,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var autoDismissJob: Job? = null

    private val _state = MutableStateFlow(HeadunitNotificationUiState())
    val state: StateFlow<HeadunitNotificationUiState> = _state.asStateFlow()

    init {
        scope.launch {
            server.incomingMessages.collect { message ->
                if (message is AutoMessage.NotificationEvent) {
                    showBanner(message)
                }
            }
        }
    }

    private fun showBanner(event: AutoMessage.NotificationEvent) {
        val now = System.currentTimeMillis()
        _state.update { current ->
            val updatedHistory = (listOf(event) + current.recentNotifications.filterNot { it.id == event.id })
                .take(MAX_HISTORY)
            current.copy(
                activeBanner = ActiveNotificationBanner(
                    event = event,
                    shownAtMs = now,
                ),
                recentNotifications = updatedHistory,
            )
        }

        autoDismissJob?.cancel()
        autoDismissJob = scope.launch {
            delay(AUTO_DISMISS_MS)
            _state.update { current ->
                if (current.activeBanner?.event?.id == event.id) {
                    current.copy(activeBanner = null)
                } else {
                    current
                }
            }
        }
    }

    fun dismissBanner(id: String) {
        autoDismissJob?.cancel()
        _state.update { current ->
            current.copy(
                activeBanner = if (current.activeBanner?.event?.id == id) null else current.activeBanner,
                recentNotifications = current.recentNotifications.filterNot { it.id == id },
            )
        }
        scope.launch {
            server.send(
                AutoMessage.NotificationAction(
                    id = id,
                    type = NotificationActionType.DISMISS,
                ),
            )
        }
    }

    fun sendQuickReply(id: String, replyText: String) {
        val trimmed = replyText.trim()
        if (trimmed.isEmpty()) return
        autoDismissJob?.cancel()
        _state.update { current ->
            current.copy(
                activeBanner = if (current.activeBanner?.event?.id == id) null else current.activeBanner,
            )
        }
        scope.launch {
            server.send(
                AutoMessage.NotificationAction(
                    id = id,
                    type = NotificationActionType.REPLY,
                    replyText = trimmed,
                ),
            )
        }
    }

    companion object {
        const val AUTO_DISMISS_MS: Long = 10_000L
        private const val MAX_HISTORY: Int = 20
        const val DEFAULT_QUICK_REPLY: String = "Sto guidando, ti scrivo appena arrivo"
        val QUICK_REPLIES: List<String> = listOf(
            DEFAULT_QUICK_REPLY,
        )
    }
}
