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

data class ActiveChatBanner(
    val message: AutoMessage.IncomingChatMessage,
    val shownAtMs: Long,
    val autoDismissMs: Long = HeadunitNotificationRepository.CHAT_AUTO_DISMISS_MS,
)

data class HeadunitNotificationUiState(
    val activeBanner: ActiveNotificationBanner? = null,
    val activeChatBanner: ActiveChatBanner? = null,
    val incomingCall: AutoMessage.IncomingCallState? = null,
    val recentNotifications: List<AutoMessage.NotificationEvent> = emptyList(),
)

class HeadunitNotificationRepository(
    private val server: AutoDriveServer,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var autoDismissJob: Job? = null
    private var chatAutoDismissJob: Job? = null

    private val _state = MutableStateFlow(HeadunitNotificationUiState())
    val state: StateFlow<HeadunitNotificationUiState> = _state.asStateFlow()

    init {
        scope.launch {
            server.incomingMessages.collect { message ->
                when (message) {
                    is AutoMessage.NotificationEvent -> showBanner(message)
                    is AutoMessage.IncomingChatMessage -> showChatBanner(message)
                    is AutoMessage.IncomingCallState -> {
                        val isIdle = message.state.equals("IDLE", ignoreCase = true)
                        _state.update { current ->
                            current.copy(incomingCall = if (isIdle) null else message)
                        }
                    }

                    else -> Unit
                }
            }
        }
    }

    private fun showChatBanner(chat: AutoMessage.IncomingChatMessage) {
        val now = System.currentTimeMillis()
        _state.update { current ->
            current.copy(
                activeChatBanner = ActiveChatBanner(
                    message = chat,
                    shownAtMs = now,
                    autoDismissMs = CHAT_AUTO_DISMISS_MS,
                ),
            )
        }
        chatAutoDismissJob?.cancel()
        chatAutoDismissJob = scope.launch {
            delay(CHAT_AUTO_DISMISS_MS)
            _state.update { current ->
                if (current.activeChatBanner?.message?.notificationKey == chat.notificationKey) {
                    current.copy(activeChatBanner = null)
                } else {
                    current
                }
            }
        }
    }

    fun readChatMessage(notificationKey: String) {
        scope.launch {
            server.send(AutoMessage.ReadChatMessage(notificationKey = notificationKey))
        }
    }

    fun replyChatMessageVoice(notificationKey: String) {
        chatAutoDismissJob?.cancel()
        _state.update { current ->
            current.copy(
                activeChatBanner = if (current.activeChatBanner?.message?.notificationKey == notificationKey) {
                    null
                } else {
                    current.activeChatBanner
                },
            )
        }
        scope.launch {
            server.send(AutoMessage.ReplyChatMessageVoice(notificationKey = notificationKey))
        }
    }

    fun dismissChatMessage(notificationKey: String) {
        chatAutoDismissJob?.cancel()
        _state.update { current ->
            current.copy(
                activeChatBanner = if (current.activeChatBanner?.message?.notificationKey == notificationKey) {
                    null
                } else {
                    current.activeChatBanner
                },
            )
        }
        scope.launch {
            server.send(AutoMessage.DismissChatMessage(notificationKey = notificationKey))
        }
    }

    fun answerIncomingCall() {
        scope.launch {
            server.send(AutoMessage.CallControlAction(action = "ANSWER"))
        }
    }

    fun rejectIncomingCall() {
        _state.update { it.copy(incomingCall = null) }
        scope.launch {
            server.send(AutoMessage.CallControlAction(action = "REJECT"))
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
        const val CHAT_AUTO_DISMISS_MS: Long = 12_000L
        private const val MAX_HISTORY: Int = 20
        const val DEFAULT_QUICK_REPLY: String = "Sto guidando, ti scrivo appena arrivo"
        val QUICK_REPLIES: List<String> = listOf(
            DEFAULT_QUICK_REPLY,
        )
    }
}
