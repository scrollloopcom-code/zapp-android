package com.scrollloop.zapp.feature.push

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

@Serializable
private data class FcmTokenProfileUpdate(
    @SerialName("fcm_token") val fcmToken: String?,
    @SerialName("fcm_updated_at") val fcmUpdatedAt: String,
    val platform: String = "android"
)

@Singleton
class PushTokenManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val supabase: SupabaseClient
) {

    /**
     * Safely retrieves the current FCM registration token.
     * Returns null when Firebase is not initialized (e.g. google-services.json absent).
     */
    suspend fun fetchCurrentToken(): String? = withContext(Dispatchers.Main.immediate) {
        val initialized = runCatching {
            FirebaseApp.getApps(context).isNotEmpty() || FirebaseApp.initializeApp(context) != null
        }.getOrDefault(false)

        if (!initialized) return@withContext null

        val task = runCatching { FirebaseMessaging.getInstance().token }.getOrNull()
            ?: return@withContext null

        suspendCancellableCoroutine { continuation ->
            task.addOnSuccessListener { token ->
                if (continuation.isActive) continuation.resume(token?.takeIf { it.isNotBlank() })
            }
            task.addOnFailureListener {
                if (continuation.isActive) continuation.resume(null)
            }
            task.addOnCanceledListener {
                if (continuation.isActive) continuation.resume(null)
            }
        }
    }

    /**
     * Updates the signed-in user's `profiles` row with `fcm_token`, `fcm_updated_at`, and `platform = "android"`.
     */
    suspend fun syncTokenToProfile(explicitToken: String? = null): Result<Unit> = runCatching {
        val userId = supabase.auth.currentUserOrNull()?.id
            ?: throw IllegalStateException("No authenticated user")
        val token = explicitToken?.takeIf { it.isNotBlank() } ?: fetchCurrentToken()
            ?: throw IllegalStateException("FCM token unavailable")

        withContext(Dispatchers.IO) {
            supabase.from("profiles").update(
                FcmTokenProfileUpdate(
                    fcmToken = token,
                    fcmUpdatedAt = Instant.now().toString(),
                    platform = "android"
                )
            ) {
                filter {
                    eq("id", userId)
                }
            }
        }
    }

    /**
     * Clears the FCM token on sign-out so signed-out devices stop receiving push notifications.
     */
    suspend fun clearTokenFromProfile(): Result<Unit> = runCatching {
        val userId = supabase.auth.currentUserOrNull()?.id ?: return@runCatching
        withContext(Dispatchers.IO) {
            supabase.from("profiles").update(
                FcmTokenProfileUpdate(
                    fcmToken = null,
                    fcmUpdatedAt = Instant.now().toString(),
                    platform = "android"
                )
            ) {
                filter {
                    eq("id", userId)
                }
            }
        }
    }
}
