package com.scrollloop.zapp.feature.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.scrollloop.zapp.BuildConfig
import com.scrollloop.zapp.core.model.SystemConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.from
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
private data class AndroidVersionResponse(
    @SerialName("min_android_version") val minAndroidVersion: String = "1",
    @SerialName("latest_android_version") val latestAndroidVersion: String = "1",
    @SerialName("apk_download_url") val apkDownloadUrl: String = "",
    @SerialName("android_release_notes") val androidReleaseNotes: String = ""
)

data class AndroidVersionInfo(
    val minVersion: Int,
    val latestVersion: Int,
    val apkDownloadUrl: String,
    val releaseNotes: String
)

sealed interface UpdateStatus {
    data class UpToDate(
        val currentVersionCode: Int,
        val latestVersionCode: Int
    ) : UpdateStatus

    data class OptionalUpdate(
        val currentVersionCode: Int,
        val info: AndroidVersionInfo
    ) : UpdateStatus

    data class ForceUpdate(
        val currentVersionCode: Int,
        val info: AndroidVersionInfo
    ) : UpdateStatus
}

sealed interface DownloadState {
    data object Idle : DownloadState
    data class Downloading(
        val bytesDownloaded: Long,
        val totalBytes: Long,
        val progress: Float
    ) : DownloadState

    data class Downloaded(val apkFile: File) : DownloadState
    data class Error(val message: String) : DownloadState
}

@Singleton
class UpdateManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val supabase: SupabaseClient
) {

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun checkForUpdate(): Result<UpdateStatus> = runCatching {
        val info = fetchFromApi().getOrElse {
            fetchFromSupabaseConfig()
        }

        val currentVersion = BuildConfig.VERSION_CODE
        when {
            currentVersion < info.minVersion -> UpdateStatus.ForceUpdate(currentVersion, info)
            currentVersion < info.latestVersion -> UpdateStatus.OptionalUpdate(currentVersion, info)
            else -> UpdateStatus.UpToDate(currentVersion, info.latestVersion)
        }
    }

    private suspend fun fetchFromApi(): Result<AndroidVersionInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder()
                .url(VERSION_API_URL)
                .header("Accept", "application/json")
                .header("Cache-Control", "no-cache")
                .get()
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    error("HTTP ${response.code} from android-version API")
                }
                val body = response.body?.string()?.takeIf { it.isNotBlank() }
                    ?: error("Empty response from android-version API")
                val parsed = json.decodeFromString<AndroidVersionResponse>(body)
                AndroidVersionInfo(
                    minVersion = parsed.minAndroidVersion.toIntOrNull() ?: 1,
                    latestVersion = parsed.latestAndroidVersion.toIntOrNull() ?: 1,
                    apkDownloadUrl = parsed.apkDownloadUrl.ifBlank { DEFAULT_APK_URL },
                    releaseNotes = parsed.androidReleaseNotes.ifBlank { "Bug fixes and improvements." }
                )
            }
        }
    }

    private suspend fun fetchFromSupabaseConfig(): AndroidVersionInfo = withContext(Dispatchers.IO) {
        val rows = supabase.from("system_config")
            .select {
                filter {
                    isIn("key", CONFIG_KEYS)
                }
            }
            .decodeList<SystemConfig>()

        val map = rows.associate { it.key to it.value }
        AndroidVersionInfo(
            minVersion = map["min_android_version"]?.toIntOrNull() ?: 1,
            latestVersion = map["latest_android_version"]?.toIntOrNull() ?: 1,
            apkDownloadUrl = map["apk_download_url"]?.takeIf { it.isNotBlank() } ?: DEFAULT_APK_URL,
            releaseNotes = map["android_release_notes"]?.takeIf { it.isNotBlank() }
                ?: "Bug fixes and improvements."
        )
    }

    fun downloadApk(downloadUrl: String): Flow<DownloadState> = flow {
        emit(DownloadState.Downloading(bytesDownloaded = 0L, totalBytes = -1L, progress = -1f))

        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        val partFile = File(updatesDir, "zapp-update.apk.part")
        val targetFile = File(updatesDir, "zapp-update.apk")

        try {
            val request = Request.Builder()
                .url(downloadUrl)
                .get()
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    emit(DownloadState.Error("Download failed (HTTP ${response.code})"))
                    return@flow
                }

                val body = response.body ?: run {
                    emit(DownloadState.Error("Empty APK download response"))
                    return@flow
                }

                val totalBytes = body.contentLength()
                var bytesDownloaded = 0L
                var lastEmitTime = 0L

                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            bytesDownloaded += read

                            val now = System.currentTimeMillis()
                            if (now - lastEmitTime >= 100L) {
                                lastEmitTime = now
                                val progress = if (totalBytes > 0L) {
                                    (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    -1f
                                }
                                emit(DownloadState.Downloading(bytesDownloaded, totalBytes, progress))
                            }
                        }
                        output.flush()
                    }
                }

                if (targetFile.exists()) targetFile.delete()
                if (!partFile.renameTo(targetFile)) {
                    partFile.copyTo(targetFile, overwrite = true)
                    partFile.delete()
                }

                emit(DownloadState.Downloading(bytesDownloaded, totalBytes, 1f))
                emit(DownloadState.Downloaded(targetFile))
            }
        } catch (t: Throwable) {
            partFile.delete()
            emit(DownloadState.Error(t.message ?: "Failed to download update"))
        }
    }.flowOn(Dispatchers.IO)

    fun canRequestPackageInstalls(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun createUnknownAppSourcesIntent(): Intent {
        return Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun openUnknownAppSourcesSettings() {
        context.startActivity(createUnknownAppSourcesIntent())
    }

    fun createInstallApkIntent(apkFile: File): Intent {
        val apkUri = FileProvider.getUriForFile(
            context,
            "${BuildConfig.APPLICATION_ID}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Launches the APK installer if permitted, or opens unknown-app-sources settings.
     * Returns true if the install intent was launched, false if permission settings were opened.
     */
    fun installApkOrRequestPermission(apkFile: File): Boolean {
        return if (!canRequestPackageInstalls()) {
            context.startActivity(createUnknownAppSourcesIntent())
            false
        } else {
            context.startActivity(createInstallApkIntent(apkFile))
            true
        }
    }

    companion object {
        private const val VERSION_API_URL = "https://zapp.scrollloop.com/api/android-version"
        private const val DEFAULT_APK_URL =
            "https://github.com/scrollloopcom-code/zapp-releases/releases/latest/download/zapp.apk"
        private val CONFIG_KEYS = listOf(
            "min_android_version",
            "latest_android_version",
            "apk_download_url",
            "android_release_notes"
        )
    }
}
