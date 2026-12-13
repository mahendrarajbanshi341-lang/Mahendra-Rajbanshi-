package com.example.data

import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class VibeChatRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    private fun requireUserId(): String {
        return auth.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
    }

    fun deterministicChatId(uidA: String, uidB: String): String {
        require(uidA.isNotBlank() && uidB.isNotBlank() && uidA != uidB) {
            "Two distinct non-blank user IDs are required for chatId"
        }
        return if (uidA < uidB) "${uidA}_${uidB}" else "${uidB}_${uidA}"
    }

    fun observeMyProfile(userId: String): Flow<UserProfile?> = flow {
        require(userId.isNotBlank()) { "userId must not be blank" }
        val path = "profiles/$userId"
        emitAll(
            db.collection("profiles").document(userId)
                .snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) {
                        snapshot.toObject(
                            UserProfile::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                        )
                    } else {
                        null
                    }
                }
                .catch { error ->
                    logStreamErrorIfActive(error, OperationType.GET, path, userId)
                    throw error
                }
        )
    }

    fun observeDiscoverableProfiles(userId: String): Flow<List<UserProfile>> = flow {
        require(userId.isNotBlank()) { "userId must not be blank" }
        val path = "profiles"
        emitAll(
            db.collection("profiles")
                .whereEqualTo("discoverable", true)
                .limit(50)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        UserProfile::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedByDescending { it.updatedAt ?: it.createdAt ?: Timestamp(0, 0) }
                }
                .catch { error ->
                    logStreamErrorIfActive(error, OperationType.LIST, path, userId)
                    throw error
                }
        )
    }

    fun observeBlockedUsers(userId: String): Flow<List<BlockedUser>> = flow {
        require(userId.isNotBlank()) { "userId must not be blank" }
        val path = "users/$userId/blocked"
        emitAll(
            db.collection("users").document(userId).collection("blocked")
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        BlockedUser::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
                }
                .catch { error ->
                    logStreamErrorIfActive(error, OperationType.LIST, path, userId)
                    throw error
                }
        )
    }

    fun observeMyChats(userId: String): Flow<List<ChatThread>> = flow {
        require(userId.isNotBlank()) { "userId must not be blank" }
        val path = "chats"
        emitAll(
            db.collection("chats")
                .whereArrayContains("participantUids", userId)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        ChatThread::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedByDescending { it.updatedAt ?: it.createdAt ?: Timestamp(0, 0) }
                }
                .catch { error ->
                    logStreamErrorIfActive(error, OperationType.LIST, path, userId)
                    throw error
                }
        )
    }

    fun observeChatMessages(userId: String, chatId: String): Flow<List<ChatMessage>> = flow {
        require(userId.isNotBlank() && chatId.isNotBlank()) { "userId and chatId must not be blank" }
        val path = "chats/$chatId/messages"
        emitAll(
            db.collection("chats").document(chatId).collection("messages")
                .whereArrayContains("participantUids", userId)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        ChatMessage::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedBy { it.createdAt ?: Timestamp(Long.MAX_VALUE / 2, 0) }
                }
                .catch { error ->
                    logStreamErrorIfActive(error, OperationType.LIST, path, userId)
                    throw error
                }
        )
    }

    suspend fun getProfile(userId: String): Result<UserProfile?> {
        val path = "profiles/$userId"
        return try {
            requireUserId()
            require(userId.isNotBlank()) { "userId must not be blank" }
            val snap = db.collection("profiles").document(userId).get().await()
            val profile = if (snap.exists()) {
                snap.toObject(
                    UserProfile::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                )
            } else {
                null
            }
            Result.success(profile)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            Result.failure(e)
        }
    }

    suspend fun saveProfile(
        displayName: String,
        age: Int,
        bio: String,
        avatarUrl: String?,
        photoData: String?,
        discoverable: Boolean,
        onlineStatus: OnlineStatus,
        isExistingProfile: Boolean
    ): Result<Unit> {
        var docPath = "profiles/${auth.currentUser?.uid ?: "unauthenticated"}"
        return try {
            val uid = requireUserId()
            val trimmedName = displayName.trim()
            val trimmedBio = bio.trim()
            require(trimmedName.length in 2..40) { "Name must be between 2 and 40 characters." }
            require(age in 18..99) { "Age must be between 18 and 99." }
            require(trimmedBio.length <= 160) { "Bio must be at most 160 characters." }
            val cleanAvatar = avatarUrl?.trim()?.take(500)
            val cleanPhotoData = photoData?.takeIf { it.isNotBlank() && it.length <= 80000 }

            val docRef = db.collection("profiles").document(uid)
            docPath = docRef.path

            if (!isExistingProfile) {
                val createPayload = mutableMapOf<String, Any>(
                    "userId" to uid,
                    "displayName" to trimmedName,
                    "age" to age.toLong(),
                    "bio" to trimmedBio,
                    "discoverable" to discoverable,
                    "onlineStatus" to onlineStatus.name,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (!cleanAvatar.isNullOrEmpty()) {
                    createPayload["avatarUrl"] = cleanAvatar
                }
                if (!cleanPhotoData.isNullOrEmpty()) {
                    createPayload["photoData"] = cleanPhotoData
                }
                docRef.set(createPayload).await()
            } else {
                val updatePayload = mutableMapOf<String, Any>(
                    "displayName" to trimmedName,
                    "age" to age.toLong(),
                    "bio" to trimmedBio,
                    "discoverable" to discoverable,
                    "onlineStatus" to onlineStatus.name,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (cleanAvatar != null) {
                    updatePayload["avatarUrl"] = cleanAvatar
                }
                if (cleanPhotoData != null) {
                    updatePayload["photoData"] = cleanPhotoData
                }
                docRef.update(updatePayload).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(
                e,
                if (isExistingProfile) OperationType.UPDATE else OperationType.CREATE,
                docPath
            )
            Result.failure(e)
        }
    }

    suspend fun sendMessage(
        myName: String,
        otherUserId: String,
        otherUserName: String,
        text: String
    ): Result<Unit> {
        var docPath = "chats"
        return try {
            val uid = requireUserId()
            require(otherUserId.isNotBlank() && otherUserId != uid) { "Invalid recipient user ID." }
            val cleanText = text.trim()
            require(cleanText.isNotEmpty() && cleanText.length <= 1000) {
                "Message must be between 1 and 1000 characters."
            }
            val cleanMyName = myName.trim().ifBlank { "User" }.take(40)
            val cleanOtherName = otherUserName.trim().ifBlank { "User" }.take(40)

            val chatId = deterministicChatId(uid, otherUserId)
            val participants = if (uid < otherUserId) listOf(uid, otherUserId) else listOf(otherUserId, uid)
            val participantNames = mapOf(
                uid to cleanMyName,
                otherUserId to cleanOtherName
            )

            val chatRef = db.collection("chats").document(chatId)
            val messageRef = chatRef.collection("messages").document()
            docPath = messageRef.path

            val existingChat = chatRef.get().await()
            val batch = db.batch()
            if (!existingChat.exists()) {
                batch.set(
                    chatRef,
                    mapOf(
                        "participantUids" to participants,
                        "participantNames" to participantNames,
                        "lastMessage" to cleanText,
                        "lastSenderId" to uid,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            } else {
                batch.update(
                    chatRef,
                    mapOf(
                        "participantNames" to participantNames,
                        "lastMessage" to cleanText,
                        "lastSenderId" to uid,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }

            batch.set(
                messageRef,
                mapOf(
                    "chatId" to chatId,
                    "senderId" to uid,
                    "senderName" to cleanMyName,
                    "participantUids" to participants,
                    "text" to cleanText,
                    "createdAt" to FieldValue.serverTimestamp()
                )
            )
            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun blockUser(blockedUserId: String, blockedName: String): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/blocked/$blockedUserId"
        return try {
            val uid = requireUserId()
            require(blockedUserId.isNotBlank() && blockedUserId != uid) { "Cannot block yourself." }
            val cleanName = blockedName.trim().ifBlank { "User" }.take(40)
            val docRef = db.collection("users").document(uid)
                .collection("blocked").document(blockedUserId)
            docPath = docRef.path
            docRef.set(
                mapOf(
                    "userId" to uid,
                    "blockedUserId" to blockedUserId,
                    "blockedName" to cleanName,
                    "createdAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun unblockUser(blockedUserId: String): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/blocked/$blockedUserId"
        return try {
            val uid = requireUserId()
            require(blockedUserId.isNotBlank()) { "Blocked user ID must not be blank." }
            val docRef = db.collection("users").document(uid)
                .collection("blocked").document(blockedUserId)
            docPath = docRef.path
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    suspend fun reportUser(
        reportedUserId: String,
        reportedUserName: String,
        reason: ReportReason,
        details: String,
        chatId: String? = null
    ): Result<Unit> {
        var docPath = "reports"
        return try {
            val uid = requireUserId()
            require(reportedUserId.isNotBlank() && reportedUserId != uid) { "Cannot report yourself." }
            val cleanName = reportedUserName.trim().ifBlank { "User" }.take(40)
            val cleanDetails = details.trim().take(300)
            val docRef = db.collection("reports").document()
            docPath = docRef.path
            val payload = mutableMapOf<String, Any>(
                "reporterId" to uid,
                "reportedUserId" to reportedUserId,
                "reportedUserName" to cleanName,
                "reason" to reason.name,
                "details" to cleanDetails,
                "createdAt" to FieldValue.serverTimestamp()
            )
            if (!chatId.isNullOrBlank()) {
                payload["chatId"] = chatId.take(260)
            }
            docRef.set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    private fun logStreamErrorIfActive(
        error: Throwable,
        operationType: OperationType,
        path: String,
        expectedUid: String
    ) {
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) return
        val exceptionToLog = firestoreError ?: (error as? Exception)
        if (exceptionToLog != null && auth.currentUser?.uid == expectedUid) {
            handleFirestoreError(exceptionToLog, operationType, path)
        }
    }
}
