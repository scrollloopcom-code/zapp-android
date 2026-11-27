package com.scrollloop.zapp

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.scrollloop.zapp.core.theme.ZappTheme
import com.scrollloop.zapp.feature.auth.AuthRepository
import com.scrollloop.zapp.feature.calls.CallViewModel
import com.scrollloop.zapp.feature.push.PushTokenManager
import com.scrollloop.zapp.feature.push.ZappFirebaseMessagingService
import com.scrollloop.zapp.feature.security.AppLockOverlay
import com.scrollloop.zapp.feature.security.BiometricLockHelper
import com.scrollloop.zapp.feature.settings.PreferencesManager
import com.scrollloop.zapp.feature.update.DownloadState
import com.scrollloop.zapp.feature.update.UpdateDialog
import com.scrollloop.zapp.feature.update.UpdateManager
import com.scrollloop.zapp.feature.update.UpdateStatus
import com.scrollloop.zapp.ui.navigation.ZappNavGraph
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    @Inject lateinit var preferencesManager: PreferencesManager
    @Inject lateinit var updateManager: UpdateManager
    @Inject lateinit var pushTokenManager: PushTokenManager
    @Inject lateinit var authRepository: AuthRepository
    @Inject lateinit var biometricLockHelper: BiometricLockHelper

    private val callViewModel: CallViewModel by viewModels()

    private var deepLinkUri by mutableStateOf<Uri?>(null)
    private var isAppLocked by mutableStateOf(false)
    private var wentToBackground = false
    private var requestedNotificationPermissionThisLaunch = false

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Permission result handled passively */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        deepLinkUri = extractDeepLinkUri(intent)

        if (savedInstanceState == null) {
            lifecycleScope.launch {
                val lockEnabled = preferencesManager.biometricLockEnabled.first()
                val hasSession = authRepository.hasActiveSession()
                if (lockEnabled && hasSession) {
                    isAppLocked = true
                }
            }
        }

        setContent {
            val themeMode by preferencesManager.themeMode.collectAsStateWithLifecycle(
                initialValue = PreferencesManager.THEME_SYSTEM
            )
            val biometricLockEnabled by preferencesManager.biometricLockEnabled.collectAsStateWithLifecycle(
                initialValue = false
            )
            val isSessionActive by authRepository.sessionActiveFlow.collectAsStateWithLifecycle(
                initialValue = authRepository.currentUserId() != null
            )

            var initialSessionChecked by remember { mutableStateOf(false) }
            var initialHasSession by remember { mutableStateOf(false) }

            var updateStatus by remember { mutableStateOf<UpdateStatus?>(null) }
            var downloadState by remember { mutableStateOf<DownloadState>(DownloadState.Idle) }
            var downloadJob by remember { mutableStateOf<Job?>(null) }
            var canInstallPackages by remember {
                mutableStateOf(updateManager.canRequestPackageInstalls())
            }
            val coroutineScope = rememberCoroutineScope()

            LaunchedEffect(Unit) {
                initialHasSession = authRepository.hasActiveSession()
                initialSessionChecked = true
            }

            LaunchedEffect(Unit) {
                updateManager.checkForUpdate().onSuccess { status ->
                    if (status is UpdateStatus.OptionalUpdate || status is UpdateStatus.ForceUpdate) {
                        updateStatus = status
                    }
                }
            }

            LaunchedEffect(isSessionActive) {
                if (isSessionActive) {
                    callViewModel.startListeningForIncomingCalls()
                    callViewModel.refreshCallLogs()
                    launch { pushTokenManager.syncTokenToProfile() }
                    requestNotificationPermissionIfNeeded()
                } else {
                    isAppLocked = false
                }
            }

            val lifecycleOwner = LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        canInstallPackages = updateManager.canRequestPackageInstalls()
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }

            val darkTheme = when (themeMode) {
                PreferencesManager.THEME_DARK -> true
                PreferencesManager.THEME_LIGHT -> false
                else -> isSystemInDarkTheme()
            }

            ZappTheme(darkTheme = darkTheme) {
                Box(modifier = Modifier.fillMaxSize()) {
                    ZappNavGraph(
                        initialSessionChecked = initialSessionChecked,
                        initialHasSession = initialHasSession,
                        isSessionActive = isSessionActive,
                        callViewModel = callViewModel,
                        deepLinkUri = deepLinkUri,
                        onDeepLinkConsumed = { deepLinkUri = null }
                    )

                    if (biometricLockEnabled && isSessionActive && isAppLocked) {
                        AppLockOverlay(
                            onUnlocked = { isAppLocked = false },
                            biometricLockHelper = biometricLockHelper
                        )
                    }

                    updateStatus?.let { status ->
                        UpdateDialog(
                            updateStatus = status,
                            downloadState = downloadState,
                            canInstallPackages = canInstallPackages,
                            onDownloadClick = { url ->
                                downloadJob?.cancel()
                                downloadJob = coroutineScope.launch {
                                    updateManager.downloadApk(url).collect { state ->
                                        downloadState = state
                                    }
                                }
                            },
                            onInstallClick = { apkFile ->
                                updateManager.installApkOrRequestPermission(apkFile)
                            },
                            onOpenInstallPermissionSettings = {
                                updateManager.openUnknownAppSourcesSettings()
                            },
                            onDismiss = {
                                if (status !is UpdateStatus.ForceUpdate) {
                                    updateStatus = null
                                    downloadState = DownloadState.Idle
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (wentToBackground) {
            wentToBackground = false
            lifecycleScope.launch {
                val lockEnabled = preferencesManager.biometricLockEnabled.first()
                val hasSession = authRepository.hasActiveSession()
                if (lockEnabled && hasSession) {
                    isAppLocked = true
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            wentToBackground = true
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractDeepLinkUri(intent)?.let { uri ->
            deepLinkUri = uri
        }
        if (authRepository.currentUserId() != null) {
            callViewModel.startListeningForIncomingCalls()
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (requestedNotificationPermissionThisLaunch) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        requestedNotificationPermissionThisLaunch = true
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun extractDeepLinkUri(intent: Intent?): Uri? {
        if (intent == null) return null
        intent.data?.let { return it }

        val conversationId = intent.getStringExtra("conversationId")
            ?: intent.getStringExtra(ZappFirebaseMessagingService.EXTRA_CONVERSATION_ID)
            ?: intent.getStringExtra("conversation_id")
        if (!conversationId.isNullOrBlank()) {
            return Uri.parse("https://zapp.scrollloop.com/chat/$conversationId")
        }

        val inviteCode = intent.getStringExtra("inviteCode")
            ?: intent.getStringExtra("invite_code")
        if (!inviteCode.isNullOrBlank()) {
            return Uri.parse("https://zapp.scrollloop.com/invite/$inviteCode")
        }

        return null
    }
}
