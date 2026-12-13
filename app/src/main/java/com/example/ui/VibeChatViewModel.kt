package com.example.ui

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.BlockedUser
import com.example.data.ChatThread
import com.example.data.OnlineStatus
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class VibeChatViewModel(
    private val repository: VibeChatRepository,
    val currentUserId: String
) : ViewModel() {

    val myProfileState: StateFlow<UiState<UserProfile?>> =
        repository.observeMyProfile(currentUserId)
            .map<UserProfile?, UiState<UserProfile?>> { UiState.Success(it) }
            .catch { error -> emit(handleStreamError("my profile", error)) }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                initialValue = UiState.Loading
            )

    private val rawDiscoverProfiles: StateFlow<UiState<List<UserProfile>>> =
        repository.observeDiscoverableProfiles(currentUserId)
            .map<List<UserProfile>, UiState<List<UserProfile>>> { UiState.Success(it) }
            .catch { error -> emit(handleStreamError("discover profiles", error)) }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                initialValue = UiState.Loading
            )

    val blockedUsersState: StateFlow<UiState<List<BlockedUser>>> =
        repository.observeBlockedUsers(currentUserId)
            .map<List<BlockedUser>, UiState<List<BlockedUser>>> { UiState.Success(it) }
            .catch { error -> emit(handleStreamError("blocked users", error)) }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                initialValue = UiState.Loading
            )

    private val rawChatsState: StateFlow<UiState<List<ChatThread>>> =
        repository.observeMyChats(currentUserId)
            .map<List<ChatThread>, UiState<List<ChatThread>>> { UiState.Success(it) }
            .catch { error -> emit(handleStreamError("chats", error)) }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                initialValue = UiState.Loading
            )

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _statusFilter = MutableStateFlow<OnlineStatus?>(null)
    val statusFilter: StateFlow<OnlineStatus?> = _statusFilter.asStateFlow()

    private val _actionMessage = MutableStateFlow<String?>(null)
    val actionMessage: StateFlow<String?> = _actionMessage.asStateFlow()

    private val _isSavingProfile = MutableStateFlow(false)
    val isSavingProfile: StateFlow<Boolean> = _isSavingProfile.asStateFlow()

    val discoverFeedState: StateFlow<UiState<List<UserProfile>>> = combine(
        rawDiscoverProfiles,
        blockedUsersState,
        _searchQuery,
        _statusFilter
    ) { profilesState, blockedState, query, status ->
        when (profilesState) {
            is UiState.Loading -> UiState.Loading
            is UiState.Error -> profilesState
            is UiState.Success -> {
                val blockedIds = (blockedState as? UiState.Success)?.data
                    ?.map { it.blockedUserId }
                    ?.toSet()
                    ?: emptySet()
                val normalizedQuery = query.trim().lowercase()
                val filtered = profilesState.data.filter { profile ->
                    profile.userId != currentUserId &&
                        profile.userId !in blockedIds &&
                        (status == null || profile.safeStatus == status) &&
                        (normalizedQuery.isEmpty() ||
                            profile.displayName.lowercase().contains(normalizedQuery) ||
                            profile.bio.lowercase().contains(normalizedQuery))
                }
                UiState.Success(filtered)
            }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = UiState.Loading
    )

    val allKnownProfilesById: StateFlow<Map<String, UserProfile>> =
        rawDiscoverProfiles.map { state ->
            (state as? UiState.Success)?.data?.associateBy { it.userId } ?: emptyMap()
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = emptyMap()
        )

    val activeChatsState: StateFlow<UiState<List<ChatThread>>> = combine(
        rawChatsState,
        blockedUsersState
    ) { chatsState, blockedState ->
        when (chatsState) {
            is UiState.Loading -> UiState.Loading
            is UiState.Error -> chatsState
            is UiState.Success -> {
                val blockedIds = (blockedState as? UiState.Success)?.data
                    ?.map { it.blockedUserId }
                    ?.toSet()
                    ?: emptySet()
                val visibleChats = chatsState.data.filter { thread ->
                    val otherId = thread.participantUids.firstOrNull { it != currentUserId }
                    otherId != null && otherId !in blockedIds
                }
                UiState.Success(visibleChats)
            }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = UiState.Loading
    )

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setStatusFilter(status: OnlineStatus?) {
        _statusFilter.value = status
    }

    fun clearActionMessage() {
        _actionMessage.value = null
    }

    fun saveProfile(
        displayName: String,
        age: Int,
        bio: String,
        avatarUrl: String?,
        photoData: String?,
        discoverable: Boolean,
        onlineStatus: OnlineStatus,
        isExistingProfile: Boolean,
        onSuccess: () -> Unit = {}
    ) {
        viewModelScope.launch {
            _isSavingProfile.value = true
            val result = repository.saveProfile(
                displayName = displayName,
                age = age,
                bio = bio,
                avatarUrl = avatarUrl,
                photoData = photoData,
                discoverable = discoverable,
                onlineStatus = onlineStatus,
                isExistingProfile = isExistingProfile
            )
            _isSavingProfile.value = false
            result.onSuccess {
                _actionMessage.value = if (isExistingProfile) "Profile updated" else "Profile is live!"
                onSuccess()
            }.onFailure { err ->
                _actionMessage.value = err.message ?: "Failed to save profile"
            }
        }
    }

    fun blockUser(blockedUserId: String, blockedName: String) {
        viewModelScope.launch {
            val result = repository.blockUser(blockedUserId, blockedName)
            result.onSuccess {
                _actionMessage.value = "$blockedName has been blocked"
            }.onFailure { err ->
                _actionMessage.value = err.message ?: "Could not block user"
            }
        }
    }

    fun unblockUser(blockedUserId: String, blockedName: String) {
        viewModelScope.launch {
            val result = repository.unblockUser(blockedUserId)
            result.onSuccess {
                _actionMessage.value = "$blockedName unblocked"
            }.onFailure { err ->
                _actionMessage.value = err.message ?: "Could not unblock user"
            }
        }
    }

    fun reportUser(
        reportedUserId: String,
        reportedUserName: String,
        reason: ReportReason,
        details: String,
        alsoBlock: Boolean
    ) {
        viewModelScope.launch {
            val reportResult = repository.reportUser(
                reportedUserId = reportedUserId,
                reportedUserName = reportedUserName,
                reason = reason,
                details = details
            )
            if (reportResult.isSuccess && alsoBlock) {
                repository.blockUser(reportedUserId, reportedUserName)
            }
            reportResult.onSuccess {
                _actionMessage.value = if (alsoBlock) {
                    "$reportedUserName reported and blocked"
                } else {
                    "Report submitted for $reportedUserName"
                }
            }.onFailure { err ->
                _actionMessage.value = err.message ?: "Failed to submit report"
            }
        }
    }

    private fun <T> handleStreamError(label: String, error: Throwable): UiState<T> {
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val rootError = firestoreError ?: error
        Log.w(TAG, "Error observing $label", rootError)
        return UiState.Error(rootError.localizedMessage ?: "Failed to load $label")
    }

    private companion object {
        const val TAG = "VibeChatVM"
        const val STOP_TIMEOUT_MILLIS = 5000L
    }
}
