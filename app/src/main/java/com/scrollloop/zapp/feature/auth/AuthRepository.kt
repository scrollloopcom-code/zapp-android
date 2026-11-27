package com.scrollloop.zapp.feature.auth

import com.scrollloop.zapp.core.model.Profile
import com.scrollloop.zapp.core.model.SystemConfig
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.providers.builtin.Email
import io.github.jan.supabase.auth.status.SessionStatus
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

sealed interface AuthGateState {
    data object Loading : AuthGateState
    data class Unauthenticated(val registrationEnabled: Boolean = true) : AuthGateState
    data class Maintenance(
        val message: String,
        val endAtIso: String? = null
    ) : AuthGateState
    data class Banned(
        val banReason: String?,
        val profile: Profile
    ) : AuthGateState
    data class Authenticated(val profile: Profile) : AuthGateState
}

@Serializable
private data class ProfilePlatformUpsert(
    val id: String,
    val username: String,
    @SerialName("display_name") val displayName: String,
    @SerialName("whatsapp_number") val whatsappNumber: String? = null,
    @SerialName("contact_email") val contactEmail: String? = null,
    val platform: String = "android",
    @SerialName("last_login_at") val lastLoginAt: String
)

@Serializable
private data class BanAppealInsert(
    @SerialName("user_id") val userId: String,
    val reason: String,
    val status: String = "pending"
)

@Singleton
class AuthRepository @Inject constructor(
    private val supabase: SupabaseClient
) {
    val sessionActiveFlow: Flow<Boolean> = supabase.auth.sessionStatus.map {
        it is SessionStatus.Authenticated
    }

    fun currentUserId(): String? = supabase.auth.currentUserOrNull()?.id

    suspend fun hasActiveSession(): Boolean {
        runCatching { supabase.auth.loadFromStorage() }
        return supabase.auth.currentSessionOrNull() != null && currentUserId() != null
    }

    suspend fun signIn(identifier: String, password: String): Profile {
        val trimmed = identifier.trim()
        require(trimmed.isNotEmpty() && password.isNotEmpty()) {
            "Please enter your username or email and password."
        }
        val authEmail = if (trimmed.contains("@")) {
            trimmed.lowercase()
        } else {
            val clean = normalizeUsername(trimmed)
            require(clean.isNotEmpty()) { "Please enter a valid username." }
            "$clean@wa-clone.local"
        }

        supabase.auth.signInWith(Email) {
            this.email = authEmail
            this.password = password
        }

        val uid = currentUserId()
            ?: error("Could not verify your session. Please try again.")

        markAndroidLogin(uid)
        return fetchCurrentProfile()
            ?: error("Could not load your profile. Please try again.")
    }

    suspend fun signUp(
        email: String,
        password: String,
        username: String,
        displayName: String,
        whatsappNumber: String
    ): Profile {
        val cleanUsername = normalizeUsername(username)
        require(USERNAME_REGEX.matches(cleanUsername)) {
            "Username must be 3–30 characters using lowercase letters, numbers, or underscores."
        }
        require(password.length >= 6) {
            "Password must be at least 6 characters."
        }

        val cleanEmail = email.trim().lowercase()
        val cleanWhatsapp = whatsappNumber.trim()
        require(cleanWhatsapp.isNotEmpty() || cleanEmail.isNotEmpty()) {
            "Please enter an email address or WhatsApp number."
        }
        if (cleanEmail.isNotEmpty()) {
            require(EMAIL_REGEX.matches(cleanEmail)) {
                "Please enter a valid email address."
            }
        }
        if (cleanWhatsapp.isNotEmpty()) {
            require(WHATSAPP_REGEX.matches(cleanWhatsapp)) {
                "Please enter a valid WhatsApp number."
            }
        }

        val available = checkUsernameAvailable(cleanUsername)
        require(available) {
            "That username is already taken."
        }

        val finalDisplayName = displayName.trim().ifEmpty { cleanUsername }
        val authEmail = cleanEmail.ifEmpty { "$cleanUsername@wa-clone.local" }

        supabase.auth.signUpWith(Email) {
            this.email = authEmail
            this.password = password
            this.data = buildJsonObject {
                put("username", cleanUsername)
                put("display_name", finalDisplayName)
                if (cleanWhatsapp.isNotEmpty()) put("whatsapp_number", cleanWhatsapp)
                if (cleanEmail.isNotEmpty()) put("contact_email", cleanEmail)
            }
        }

        if (supabase.auth.currentSessionOrNull() == null) {
            runCatching {
                supabase.auth.signInWith(Email) {
                    this.email = authEmail
                    this.password = password
                }
            }
        }

        val uid = currentUserId()
            ?: error("Account created. Please sign in to continue.")

        val nowIso = Instant.now().toString()
        supabase.from("profiles").upsert(
            ProfilePlatformUpsert(
                id = uid,
                username = cleanUsername,
                displayName = finalDisplayName,
                whatsappNumber = cleanWhatsapp.ifEmpty { null },
                contactEmail = cleanEmail.ifEmpty { null },
                platform = "android",
                lastLoginAt = nowIso
            )
        ) {
            onConflict = "id"
        }

        return fetchCurrentProfile()
            ?: Profile(
                id = uid,
                username = cleanUsername,
                displayName = finalDisplayName,
                whatsappNumber = cleanWhatsapp.ifEmpty { null },
                contactEmail = cleanEmail.ifEmpty { null }
            )
    }

    suspend fun checkUsernameAvailable(username: String): Boolean {
        val clean = normalizeUsername(username)
        if (!USERNAME_REGEX.matches(clean)) return false
        return runCatching {
            supabase.postgrest.rpc(
                function = "check_username_available",
                parameters = buildJsonObject { put("p_username", clean) }
            ).decodeAs<Boolean>()
        }.getOrDefault(true)
    }

    suspend fun fetchCurrentProfile(): Profile? {
        val uid = currentUserId() ?: return null
        return supabase.from("profiles")
            .select {
                filter { eq("id", uid) }
            }
            .decodeSingleOrNull<Profile>()
    }

    suspend fun markAndroidLogin(userId: String) {
        val nowIso = Instant.now().toString()
        runCatching {
            supabase.from("profiles").update({
                set("platform", "android")
                set("last_login_at", nowIso)
            }) {
                filter { eq("id", userId) }
            }
        }
    }

    suspend fun fetchSystemConfigMap(): Map<String, String> {
        val rows = runCatching {
            supabase.from("system_config")
                .select()
                .decodeList<SystemConfig>()
        }.getOrDefault(emptyList())
        return rows.associate { it.key to it.value }
    }

    suspend fun checkSystemAndBanStatus(): AuthGateState {
        val config = fetchSystemConfigMap()
        val maintenanceMode = config["maintenance_mode"]?.equals("true", ignoreCase = true) == true
        if (maintenanceMode) {
            val msg = config["maintenance_message"]?.takeIf { it.isNotBlank() }
                ?: "Zapp is undergoing scheduled maintenance. Please check back shortly."
            val endAt = config["maintenance_end_at"]?.takeIf { it.isNotBlank() }
            return AuthGateState.Maintenance(message = msg, endAtIso = endAt)
        }

        val registrationEnabled = config["registration_enabled"]?.equals("false", ignoreCase = true) != true

        if (!hasActiveSession()) {
            return AuthGateState.Unauthenticated(registrationEnabled = registrationEnabled)
        }

        val profile = fetchCurrentProfile()
            ?: return AuthGateState.Unauthenticated(registrationEnabled = registrationEnabled)

        if (profile.isBanned) {
            return AuthGateState.Banned(banReason = profile.banReason, profile = profile)
        }

        markAndroidLogin(profile.id)
        return AuthGateState.Authenticated(profile)
    }

    suspend fun submitBanAppeal(reason: String) {
        val uid = currentUserId() ?: error("Please sign in first.")
        val clean = reason.trim()
        require(clean.length >= 10) {
            "Please provide a short explanation (at least 10 characters)."
        }
        supabase.from("ban_appeals").insert(
            BanAppealInsert(
                userId = uid,
                reason = clean,
                status = "pending"
            )
        )
    }

    suspend fun signOut() {
        runCatching { supabase.auth.signOut() }
    }

    companion object {
        private val USERNAME_REGEX = Regex("^[a-z0-9_]{3,30}$")
        private val EMAIL_REGEX = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
        private val WHATSAPP_REGEX = Regex("^\\+?[0-9\\s\\-()]{7,20}$")

        fun normalizeUsername(raw: String): String {
            return raw.trim()
                .removePrefix("@")
                .lowercase()
                .replace(Regex("[^a-z0-9_]"), "")
                .take(30)
        }
    }
}
