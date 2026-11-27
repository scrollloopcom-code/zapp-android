package com.scrollloop.zapp.ui.navigation

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.scrollloop.zapp.core.theme.ZappEmerald
import com.scrollloop.zapp.feature.auth.AuthScreen
import com.scrollloop.zapp.feature.calls.CallScreen
import com.scrollloop.zapp.feature.calls.CallViewModel
import com.scrollloop.zapp.feature.calls.CallsScreen
import com.scrollloop.zapp.feature.chat.ConversationScreen
import com.scrollloop.zapp.feature.chat.HomeScreen
import com.scrollloop.zapp.feature.contacts.ContactsScreen
import com.scrollloop.zapp.feature.qr.InviteScreen
import com.scrollloop.zapp.feature.qr.QrScannerScreen
import com.scrollloop.zapp.feature.settings.SettingsScreen
import com.scrollloop.zapp.feature.status.StatusScreen

object ZappRoutes {
    const val AUTH = "auth"
    const val HOME = "home"
    const val CHAT = "chat/{conversationId}"
    const val CALL = "call/{conversationId}/{kind}"
    const val STATUS = "status"
    const val CONTACTS = "contacts"
    const val SETTINGS = "settings"
    const val QR = "qr"
    const val INVITE = "invite/{code}"

    fun chat(conversationId: String) = "chat/${Uri.encode(conversationId)}"
    fun call(conversationId: String, kind: String) = "call/${Uri.encode(conversationId)}/${Uri.encode(kind)}"
    fun invite(code: String) = "invite/${Uri.encode(code)}"
}

@Composable
fun ZappNavGraph(
    initialSessionChecked: Boolean = true,
    initialHasSession: Boolean = false,
    isSessionActive: Boolean = false,
    callViewModel: CallViewModel = hiltViewModel(),
    deepLinkUri: Uri? = null,
    onDeepLinkConsumed: () -> Unit = {}
) {
    if (!initialSessionChecked) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = ZappEmerald)
            }
        }
        return
    }

    val navController = rememberNavController()
    val startDestination = remember(initialHasSession) {
        if (initialHasSession) ZappRoutes.HOME else ZappRoutes.AUTH
    }

    var pendingAuthenticatedDeepLink by remember { mutableStateOf<Uri?>(null) }

    val callUiState by callViewModel.uiState.collectAsStateWithLifecycle()
    val activeCall = callUiState.activeCall

    // Route globally to CallScreen whenever an active incoming or outgoing call starts
    LaunchedEffect(activeCall?.callId) {
        val call = activeCall ?: return@LaunchedEffect
        val currentRoute = navController.currentBackStackEntry?.destination?.route
        if (currentRoute != ZappRoutes.CALL) {
            navController.navigate(ZappRoutes.call(call.conversationId, call.kind)) {
                launchSingleTop = true
            }
        }
    }

    // Handle App Links & push notification deep links
    LaunchedEffect(deepLinkUri, isSessionActive) {
        val uri = deepLinkUri ?: pendingAuthenticatedDeepLink ?: return@LaunchedEffect
        val segments = uri.pathSegments
        when {
            segments.size >= 2 && segments[0] == "chat" -> {
                if (isSessionActive) {
                    pendingAuthenticatedDeepLink = null
                    navController.navigate(ZappRoutes.chat(segments[1])) {
                        launchSingleTop = true
                    }
                    if (deepLinkUri != null) onDeepLinkConsumed()
                } else {
                    pendingAuthenticatedDeepLink = uri
                    if (deepLinkUri != null) onDeepLinkConsumed()
                }
            }

            segments.size >= 2 && segments[0] == "invite" -> {
                pendingAuthenticatedDeepLink = null
                navController.navigate(ZappRoutes.invite(segments[1])) {
                    launchSingleTop = true
                }
                if (deepLinkUri != null) onDeepLinkConsumed()
            }

            else -> {
                if (deepLinkUri != null) onDeepLinkConsumed()
            }
        }
    }

    NavHost(
        navController = navController,
        startDestination = startDestination
    ) {
        composable(ZappRoutes.AUTH) {
            AuthScreen(
                onAuthSuccess = {
                    val target = pendingAuthenticatedDeepLink
                    navController.navigate(ZappRoutes.HOME) {
                        popUpTo(ZappRoutes.AUTH) { inclusive = true }
                        launchSingleTop = true
                    }
                    val segments = target?.pathSegments
                    if (segments != null && segments.size >= 2 && segments[0] == "chat") {
                        pendingAuthenticatedDeepLink = null
                        navController.navigate(ZappRoutes.chat(segments[1])) {
                            launchSingleTop = true
                        }
                    }
                }
            )
        }

        composable(ZappRoutes.HOME) {
            HomeScreen(
                onOpenChat = { conversationId ->
                    navController.navigate(ZappRoutes.chat(conversationId))
                },
                onOpenContacts = {
                    navController.navigate(ZappRoutes.CONTACTS)
                },
                onOpenSettings = {
                    navController.navigate(ZappRoutes.SETTINGS)
                },
                onOpenQr = {
                    navController.navigate(ZappRoutes.QR)
                },
                statusContent = {
                    StatusScreen(
                        onOpenConversation = { conversationId ->
                            navController.navigate(ZappRoutes.chat(conversationId))
                        }
                    )
                },
                callsContent = {
                    CallsScreen(
                        onStartCall = { conversationId, peer, kind ->
                            callViewModel.startCall(
                                conversationId = conversationId,
                                kind = kind,
                                callee = peer
                            )
                            navController.navigate(ZappRoutes.call(conversationId, kind)) {
                                launchSingleTop = true
                            }
                        },
                        onOpenConversation = { conversationId ->
                            navController.navigate(ZappRoutes.chat(conversationId))
                        },
                        viewModel = callViewModel
                    )
                }
            )
        }

        composable(
            route = ZappRoutes.CHAT,
            arguments = listOf(navArgument("conversationId") { type = NavType.StringType })
        ) { backStackEntry ->
            val conversationId = backStackEntry.arguments?.getString("conversationId").orEmpty()
            ConversationScreen(
                conversationId = conversationId,
                onBack = { navController.popBackStack() },
                onStartCall = { kind ->
                    navController.navigate(ZappRoutes.call(conversationId, kind)) {
                        launchSingleTop = true
                    }
                }
            )
        }

        composable(
            route = ZappRoutes.CALL,
            arguments = listOf(
                navArgument("conversationId") { type = NavType.StringType },
                navArgument("kind") { type = NavType.StringType }
            )
        ) { backStackEntry ->
            val conversationId = backStackEntry.arguments?.getString("conversationId").orEmpty()
            val kind = backStackEntry.arguments?.getString("kind").orEmpty().ifBlank { "voice" }
            CallScreen(
                conversationId = conversationId,
                kind = kind,
                onNavigateBack = { navController.popBackStack() },
                viewModel = callViewModel
            )
        }

        composable(ZappRoutes.STATUS) {
            StatusScreen(
                onOpenConversation = { conversationId ->
                    navController.navigate(ZappRoutes.chat(conversationId))
                }
            )
        }

        composable(ZappRoutes.CONTACTS) {
            ContactsScreen(
                onBack = { navController.popBackStack() },
                onOpenChat = { conversationId ->
                    navController.navigate(ZappRoutes.chat(conversationId)) {
                        popUpTo(ZappRoutes.CONTACTS) { inclusive = true }
                    }
                }
            )
        }

        composable(ZappRoutes.SETTINGS) {
            SettingsScreen(
                onNavigateBack = { navController.popBackStack() },
                onSignedOut = {
                    navController.navigate(ZappRoutes.AUTH) {
                        popUpTo(0) { inclusive = true }
                        launchSingleTop = true
                    }
                }
            )
        }

        composable(ZappRoutes.QR) {
            QrScannerScreen(
                onNavigateBack = { navController.popBackStack() },
                onInviteCodeScanned = { code ->
                    navController.navigate(ZappRoutes.invite(code)) {
                        popUpTo(ZappRoutes.QR) { inclusive = true }
                    }
                }
            )
        }

        composable(
            route = ZappRoutes.INVITE,
            arguments = listOf(navArgument("code") { type = NavType.StringType })
        ) { backStackEntry ->
            val code = backStackEntry.arguments?.getString("code").orEmpty()
            InviteScreen(
                code = code,
                onNavigateBack = { navController.popBackStack() },
                onConversationJoined = { conversationId ->
                    navController.navigate(ZappRoutes.chat(conversationId)) {
                        popUpTo(ZappRoutes.INVITE) { inclusive = true }
                    }
                },
                onAuthRequired = {
                    navController.navigate(ZappRoutes.AUTH) {
                        launchSingleTop = true
                    }
                }
            )
        }
    }
}
