package com.example.data

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class OnlineStatus(val label: String) {
    ONLINE("Live Now"),
    CHATTING("In Chat"),
    AWAY("Away");

    companion object {
        fun fromRaw(raw: String?): OnlineStatus =
            entries.firstOrNull { it.name == raw } ?: ONLINE
    }
}

enum class ReportReason(val label: String) {
    SPAM("Spam or scam"),
    HARASSMENT("Harassment or bullying"),
    INAPPROPRIATE_CONTENT("Inappropriate behavior"),
    FAKE_PROFILE("Fake or misleading profile"),
    OTHER("Other safety concern");

    companion object {
        fun fromRaw(raw: String?): ReportReason =
            entries.firstOrNull { it.name == raw } ?: OTHER
    }
}

@Keep
@IgnoreExtraProperties
data class UserProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val displayName: String = "",
    val age: Long = 18L,
    val bio: String = "",
    val avatarUrl: String = "",
    val photoData: String = "",
    val discoverable: Boolean = true,
    val onlineStatus: String = OnlineStatus.ONLINE.name,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    val safeStatus: OnlineStatus
        get() = OnlineStatus.fromRaw(onlineStatus)
}

@Keep
@IgnoreExtraProperties
data class BlockedUser(
    @DocumentId val id: String = "",
    val userId: String = "",
    val blockedUserId: String = "",
    val blockedName: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class ChatThread(
    @DocumentId val id: String = "",
    val participantUids: List<String> = emptyList(),
    val participantNames: Map<String, String> = emptyMap(),
    val lastMessage: String = "",
    val lastSenderId: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class ChatMessage(
    @DocumentId val id: String = "",
    val chatId: String = "",
    val senderId: String = "",
    val senderName: String = "",
    val participantUids: List<String> = emptyList(),
    val text: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class UserReport(
    @DocumentId val id: String = "",
    val reporterId: String = "",
    val reportedUserId: String = "",
    val reportedUserName: String = "",
    val reason: String = ReportReason.OTHER.name,
    val details: String = "",
    val chatId: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}
