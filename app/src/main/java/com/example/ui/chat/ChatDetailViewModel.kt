package com.example.ui.chat

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.ChatMessage
import com.example.data.ReportReason
import com.example.data.UiState
import com.example.data.UserProfile
import com.example.data.VibeChatRepository
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ChatDetailViewModel(
    private val repository: VibeChatRepository,
    val currentUserId: String,
    val otherUserId: String
) : ViewModel() {

    val chatId: String = repository.deterministicChatId(currentUserId, otherUserId)

    private val _otherProfile = MutableStateFlow<UserProfile?>(null)
    val otherProfile: StateFlow<UserProfile?> = _otherProfile.asStateFlow()

    val messagesState: StateFlow<UiState<List<ChatMessage>>> =
        repository.observeChatMessages(currentUserId, chatId)
            .map<List<ChatMessage>, UiState<List<ChatMessage>>> { UiState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val rootError = firestoreError ?: error
                Log.w(TAG, "Error observing messages", rootError)
                emit(UiState.Error(rootError.localizedMessage ?: "Failed to load messages"))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                initialValue = UiState.Loading
            )

    val isOtherUserBlocked: StateFlow<Boolean> =
        repository.observeBlockedUsers(currentUserId)
            .map { list -> list.any { it.blockedUserId == otherUserId } }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                emit(false)
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                initialValue = false
            )

    private val _isSending = MutableStateFlow(false)
    val isSending: StateFlow<Boolean> = _isSending.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    init {
        loadOtherProfile()
    }

    private fun loadOtherProfile() {
        viewModelScope.launch {
            repository.getProfile(otherUserId).onSuccess { profile ->
                _otherProfile.value = profile
            }
        }
    }

    fun clearStatusBanner() {
        _statusBanner.value = null
    }

    fun sendMessage(myName: String, fallbackOtherName: String, text: String, onSent: () -> Unit) {
        val clean = text.trim()
        if (clean.isEmpty() || _isSending.value) return
        val recipientName = _otherProfile.value?.displayName?.ifBlank { fallbackOtherName } ?: fallbackOtherName
        viewModelScope.launch {
            _isSending.value = true
            val result = repository.sendMessage(
                myName = myName,
                otherUserId = otherUserId,
                otherUserName = recipientName,
                text = clean
            )
            _isSending.value = false
            result.onSuccess {
                onSent()
            }.onFailure { err ->
                _statusBanner.value = err.message ?: "Failed to send message"
            }
        }
    }

    fun blockOtherUser(displayName: String) {
        viewModelScope.launch {
            repository.blockUser(otherUserId, displayName)
                .onSuccess { _statusBanner.value = "$displayName blocked" }
                .onFailure { err -> _statusBanner.value = err.message ?: "Failed to block user" }
        }
    }

    fun unblockOtherUser(displayName: String) {
        viewModelScope.launch {
            repository.unblockUser(otherUserId)
                .onSuccess { _statusBanner.value = "$displayName unblocked" }
                .onFailure { err -> _statusBanner.value = err.message ?: "Failed to unblock user" }
        }
    }

    fun reportOtherUser(
        displayName: String,
        reason: ReportReason,
        details: String,
        alsoBlock: Boolean
    ) {
        viewModelScope.launch {
            val res = repository.reportUser(
                reportedUserId = otherUserId,
                reportedUserName = displayName,
                reason = reason,
                details = details,
                chatId = chatId
            )
            if (res.isSuccess && alsoBlock) {
                repository.blockUser(otherUserId, displayName)
            }
            res.onSuccess {
                _statusBanner.value = if (alsoBlock) {
                    "$displayName reported and blocked"
                } else {
                    "Report submitted"
                }
            }.onFailure { err ->
                _statusBanner.value = err.message ?: "Failed to submit report"
            }
        }
    }

    private companion object {
        const val TAG = "ChatDetailVM"
        const val STOP_TIMEOUT_MILLIS = 5000L
    }
}
