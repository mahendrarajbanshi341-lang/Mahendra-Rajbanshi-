package com.example

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.data.UiState
import com.example.data.VibeChatRepository
import com.example.ui.VibeChatViewModel
import com.example.ui.auth.AuthScreen
import com.example.ui.auth.signOutUser
import com.example.ui.chat.ChatDetailViewModel
import com.example.ui.chat.ChatScreen
import com.example.ui.chats.ChatsListScreen
import com.example.ui.home.HomeScreen
import com.example.ui.profile.ProfileScreen
import com.example.ui.theme.VibeChatTheme
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore

const val ROUTE_MAIN = "main"
const val ROUTE_CHAT = "chat/{otherUserId}/{otherUserName}"

enum class MainTab {
    DISCOVER,
    CHATS,
    PROFILE
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            VibeChatTheme {
                AppContent()
            }
        }
    }
}

@Composable
fun AppContent() {
    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }
    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            currentUser = auth.currentUser
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }

    val user = currentUser
    if (user == null) {
        AuthScreen(onAuthSuccess = { currentUser = Firebase.auth.currentUser })
    } else {
        val uid = user.uid
        key(uid) {
            AuthenticatedApp(
                currentUserId = uid,
                googleDisplayName = user.displayName.orEmpty(),
                googlePhotoUrl = user.photoUrl?.toString().orEmpty()
            )
        }
    }
}

@Composable
private fun AuthenticatedApp(
    currentUserId: String,
    googleDisplayName: String,
    googlePhotoUrl: String
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val mainViewModel: VibeChatViewModel = viewModel(
        key = currentUserId,
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY]) {
                    "APPLICATION_KEY missing from CreationExtras"
                }
                val databaseId = app.getString(R.string.firestore_database_id)
                val db = FirebaseFirestore.getInstance(databaseId)
                VibeChatViewModel(VibeChatRepository(db), currentUserId)
            }
        }
    )

    val myProfileState by mainViewModel.myProfileState.collectAsStateWithLifecycle()
    val discoverState by mainViewModel.discoverFeedState.collectAsStateWithLifecycle()
    val blockedUsersState by mainViewModel.blockedUsersState.collectAsStateWithLifecycle()
    val chatsState by mainViewModel.activeChatsState.collectAsStateWithLifecycle()
    val profilesById by mainViewModel.allKnownProfilesById.collectAsStateWithLifecycle()
    val searchQuery by mainViewModel.searchQuery.collectAsStateWithLifecycle()
    val statusFilter by mainViewModel.statusFilter.collectAsStateWithLifecycle()
    val actionMessage by mainViewModel.actionMessage.collectAsStateWithLifecycle()
    val isSavingProfile by mainViewModel.isSavingProfile.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(actionMessage) {
        actionMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            mainViewModel.clearActionMessage()
        }
    }

    val navController = rememberNavController()
    var selectedTab by rememberSaveable { mutableStateOf(MainTab.DISCOVER) }

    val blockedUsers = (blockedUsersState as? UiState.Success)?.data.orEmpty()

    when (val profileState = myProfileState) {
        is UiState.Loading -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            }
        }
        is UiState.Error -> {
            Scaffold(snackbarHost = { SnackbarHost(snackbarHostState) }) { padding ->
                ProfileScreen(
                    existingProfile = null,
                    initialNameFromGoogle = googleDisplayName,
                    initialAvatarFromGoogle = googlePhotoUrl,
                    blockedUsers = blockedUsers,
                    isSaving = isSavingProfile,
                    isOnboarding = true,
                    onSaveProfile = { name, age, bio, avatarUrl, photoData, discoverable, status ->
                        mainViewModel.saveProfile(
                            displayName = name,
                            age = age,
                            bio = bio,
                            avatarUrl = avatarUrl,
                            photoData = photoData,
                            discoverable = discoverable,
                            onlineStatus = status,
                            isExistingProfile = false
                        )
                    },
                    onUnblockUser = { id, name -> mainViewModel.unblockUser(id, name) },
                    onSignOut = { signOutUser(credentialManager, scope) },
                    modifier = Modifier.padding(padding)
                )
            }
        }
        is UiState.Success -> {
            val myProfile = profileState.data
            if (myProfile == null) {
                Scaffold(snackbarHost = { SnackbarHost(snackbarHostState) }) { padding ->
                    ProfileScreen(
                        existingProfile = null,
                        initialNameFromGoogle = googleDisplayName,
                        initialAvatarFromGoogle = googlePhotoUrl,
                        blockedUsers = blockedUsers,
                        isSaving = isSavingProfile,
                        isOnboarding = true,
                        onSaveProfile = { name, age, bio, avatarUrl, photoData, discoverable, status ->
                            mainViewModel.saveProfile(
                                displayName = name,
                                age = age,
                                bio = bio,
                                avatarUrl = avatarUrl,
                                photoData = photoData,
                                discoverable = discoverable,
                                onlineStatus = status,
                                isExistingProfile = false
                            )
                        },
                        onUnblockUser = { id, name -> mainViewModel.unblockUser(id, name) },
                        onSignOut = { signOutUser(credentialManager, scope) },
                        modifier = Modifier.padding(padding)
                    )
                }
            } else {
                NavHost(
                    navController = navController,
                    startDestination = ROUTE_MAIN
                ) {
                    composable(ROUTE_MAIN) {
                        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                            val useRail = maxWidth >= 600.dp

                            Scaffold(
                                snackbarHost = { SnackbarHost(snackbarHostState) },
                                bottomBar = {
                                    if (!useRail) {
                                        NavigationBar(
                                            containerColor = MaterialTheme.colorScheme.surface
                                        ) {
                                            NavigationBarItem(
                                                selected = selectedTab == MainTab.DISCOVER,
                                                onClick = { selectedTab = MainTab.DISCOVER },
                                                icon = {
                                                    Icon(
                                                        imageVector = if (selectedTab == MainTab.DISCOVER) {
                                                            Icons.Filled.Explore
                                                        } else {
                                                            Icons.Outlined.Explore
                                                        },
                                                        contentDescription = stringResource(R.string.nav_discover)
                                                    )
                                                },
                                                label = { Text(stringResource(R.string.nav_discover)) },
                                                modifier = Modifier.testTag("nav_discover")
                                            )
                                            NavigationBarItem(
                                                selected = selectedTab == MainTab.CHATS,
                                                onClick = { selectedTab = MainTab.CHATS },
                                                icon = {
                                                    Icon(
                                                        imageVector = if (selectedTab == MainTab.CHATS) {
                                                            Icons.Filled.ChatBubble
                                                        } else {
                                                            Icons.Outlined.ChatBubbleOutline
                                                        },
                                                        contentDescription = stringResource(R.string.nav_chats)
                                                    )
                                                },
                                                label = { Text(stringResource(R.string.nav_chats)) },
                                                modifier = Modifier.testTag("nav_chats")
                                            )
                                            NavigationBarItem(
                                                selected = selectedTab == MainTab.PROFILE,
                                                onClick = { selectedTab = MainTab.PROFILE },
                                                icon = {
                                                    Icon(
                                                        imageVector = if (selectedTab == MainTab.PROFILE) {
                                                            Icons.Filled.Person
                                                        } else {
                                                            Icons.Outlined.Person
                                                        },
                                                        contentDescription = stringResource(R.string.nav_profile)
                                                    )
                                                },
                                                label = { Text(stringResource(R.string.nav_profile)) },
                                                modifier = Modifier.testTag("nav_profile")
                                            )
                                        }
                                    }
                                }
                            ) { innerPadding ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(innerPadding)
                                ) {
                                    if (useRail) {
                                        NavigationRail(
                                            containerColor = MaterialTheme.colorScheme.surface
                                        ) {
                                            NavigationRailItem(
                                                selected = selectedTab == MainTab.DISCOVER,
                                                onClick = { selectedTab = MainTab.DISCOVER },
                                                icon = {
                                                    Icon(
                                                        imageVector = if (selectedTab == MainTab.DISCOVER) {
                                                            Icons.Filled.Explore
                                                        } else {
                                                            Icons.Outlined.Explore
                                                        },
                                                        contentDescription = stringResource(R.string.nav_discover)
                                                    )
                                                },
                                                label = { Text(stringResource(R.string.nav_discover)) }
                                            )
                                            NavigationRailItem(
                                                selected = selectedTab == MainTab.CHATS,
                                                onClick = { selectedTab = MainTab.CHATS },
                                                icon = {
                                                    Icon(
                                                        imageVector = if (selectedTab == MainTab.CHATS) {
                                                            Icons.Filled.ChatBubble
                                                        } else {
                                                            Icons.Outlined.ChatBubbleOutline
                                                        },
                                                        contentDescription = stringResource(R.string.nav_chats)
                                                    )
                                                },
                                                label = { Text(stringResource(R.string.nav_chats)) }
                                            )
                                            NavigationRailItem(
                                                selected = selectedTab == MainTab.PROFILE,
                                                onClick = { selectedTab = MainTab.PROFILE },
                                                icon = {
                                                    Icon(
                                                        imageVector = if (selectedTab == MainTab.PROFILE) {
                                                            Icons.Filled.Person
                                                        } else {
                                                            Icons.Outlined.Person
                                                        },
                                                        contentDescription = stringResource(R.string.nav_profile)
                                                    )
                                                },
                                                label = { Text(stringResource(R.string.nav_profile)) }
                                            )
                                        }
                                    }

                                    Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                                        when (selectedTab) {
                                            MainTab.DISCOVER -> HomeScreen(
                                                myProfile = myProfile,
                                                discoverState = discoverState,
                                                searchQuery = searchQuery,
                                                statusFilter = statusFilter,
                                                onSearchQueryChange = mainViewModel::setSearchQuery,
                                                onStatusFilterChange = mainViewModel::setStatusFilter,
                                                onOpenChat = { target ->
                                                    val encodedName = Uri.encode(target.displayName)
                                                    navController.navigate("chat/${target.userId}/$encodedName")
                                                },
                                                onOpenProfile = { selectedTab = MainTab.PROFILE },
                                                onBlockUser = mainViewModel::blockUser,
                                                onReportUser = mainViewModel::reportUser
                                            )
                                            MainTab.CHATS -> ChatsListScreen(
                                                currentUserId = currentUserId,
                                                chatsState = chatsState,
                                                profilesById = profilesById,
                                                onOpenChat = { otherId, otherName ->
                                                    val encodedName = Uri.encode(otherName)
                                                    navController.navigate("chat/$otherId/$encodedName")
                                                },
                                                onNavigateToDiscover = { selectedTab = MainTab.DISCOVER }
                                            )
                                            MainTab.PROFILE -> ProfileScreen(
                                                existingProfile = myProfile,
                                                initialNameFromGoogle = googleDisplayName,
                                                initialAvatarFromGoogle = googlePhotoUrl,
                                                blockedUsers = blockedUsers,
                                                isSaving = isSavingProfile,
                                                isOnboarding = false,
                                                onSaveProfile = { name, age, bio, avatarUrl, photoData, discoverable, status ->
                                                    mainViewModel.saveProfile(
                                                        displayName = name,
                                                        age = age,
                                                        bio = bio,
                                                        avatarUrl = avatarUrl,
                                                        photoData = photoData,
                                                        discoverable = discoverable,
                                                        onlineStatus = status,
                                                        isExistingProfile = true
                                                    )
                                                },
                                                onUnblockUser = mainViewModel::unblockUser,
                                                onSignOut = { signOutUser(credentialManager, scope) }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    composable(
                        route = ROUTE_CHAT,
                        arguments = listOf(
                            navArgument("otherUserId") { type = NavType.StringType },
                            navArgument("otherUserName") { type = NavType.StringType }
                        )
                    ) { backStackEntry ->
                        val otherUserId = backStackEntry.arguments?.getString("otherUserId").orEmpty()
                        val otherUserName = Uri.decode(
                            backStackEntry.arguments?.getString("otherUserName").orEmpty()
                        ).ifBlank { "User" }

                        val chatViewModel: ChatDetailViewModel = viewModel(
                            key = "${currentUserId}_$otherUserId",
                            factory = viewModelFactory {
                                initializer {
                                    val app = checkNotNull(this[APPLICATION_KEY]) {
                                        "APPLICATION_KEY missing from CreationExtras"
                                    }
                                    val databaseId = app.getString(R.string.firestore_database_id)
                                    val db = FirebaseFirestore.getInstance(databaseId)
                                    ChatDetailViewModel(
                                        repository = VibeChatRepository(db),
                                        currentUserId = currentUserId,
                                        otherUserId = otherUserId
                                    )
                                }
                            }
                        )

                        ChatScreen(
                            viewModel = chatViewModel,
                            myDisplayName = myProfile.displayName,
                            fallbackOtherName = otherUserName,
                            onBack = { navController.popBackStack() }
                        )
                    }
                }
            }
        }
    }
}
