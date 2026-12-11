package com.gohj99.galaxywatchhelper.runtime

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

private const val MIRROR_RELEASE_API = "https://api.github.gohj99.site/repos/gohj99/Galaxy-Watch-Helper/releases/latest"
private const val OFFICIAL_RELEASE_API = "https://api.github.com/repos/gohj99/Galaxy-Watch-Helper/releases/latest"
private const val MIRROR_GITHUB_BASE = "https://github.gohj99.site"
private const val OFFICIAL_GITHUB_BASE = "https://github.com"
private const val RELEASE_PAGE = "https://github.com/gohj99/Galaxy-Watch-Helper/releases/latest"
private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
private const val CHECK_RETRY_DELAY_MS = 5_000L

enum class UpdatePhase {
    IDLE,
    CHECKING,
    RETRY_WAIT,
    UP_TO_DATE,
    AVAILABLE,
    DOWNLOADING,
    READY_TO_INSTALL,
    AWAITING_INSTALL_PERMISSION,
    INSTALLER_OPENED,
    INSTALLING,
    INSTALLED,
    ERROR,
}

data class UpdateRelease(
    val version: String,
    val title: String,
    val notes: String,
    val pageUrl: String,
    val apkUrl: String,
    val fallbackApkUrl: String,
)

data class UpdateSnapshot(
    val phase: UpdatePhase = UpdatePhase.IDLE,
    val release: UpdateRelease? = null,
    val error: String? = null,
    val openUpdatePage: Boolean = false,
)

/** Process-wide update flow shared by the startup check and Compose screens. */
object UpdateManager {
    var state by mutableStateOf(UpdateSnapshot())
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var checkJob: Job? = null
    private var startupCheckStarted = false
    private var waitingForInstallPermission = false
    private var downloadedApk: File? = null

    fun checkOnStartup(context: Context) {
        if (startupCheckStarted) return
        startupCheckStarted = true
        checkForUpdates(context, openPageWhenAvailable = true)
    }

    fun checkForUpdates(context: Context, openPageWhenAvailable: Boolean = false) {
        if (checkJob?.isActive == true) return
        val appContext = context.applicationContext
        checkJob = scope.launch {
            while (true) {
                state = UpdateSnapshot(phase = UpdatePhase.CHECKING)
                try {
                    val release = withContext(Dispatchers.IO) { fetchLatestRelease(appContext) }
                    state = if (release == null) {
                        UpdateSnapshot(phase = UpdatePhase.UP_TO_DATE)
                    } else {
                        UpdateSnapshot(
                            phase = UpdatePhase.AVAILABLE,
                            release = release,
                            openUpdatePage = openPageWhenAvailable,
                        )
                    }
                    break
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    state = UpdateSnapshot(
                        phase = UpdatePhase.RETRY_WAIT,
                        error = error.message ?: error.javaClass.simpleName,
                    )
                    delay(CHECK_RETRY_DELAY_MS)
                }
            }
        }
    }

    fun consumeAutoOpenRequest() {
        if (state.openUpdatePage) state = state.copy(openUpdatePage = false)
    }

    fun downloadAndInstall(context: Context) {
        val release = state.release ?: return
        if (state.phase == UpdatePhase.DOWNLOADING || state.phase == UpdatePhase.INSTALLING) return
        val appContext = context.applicationContext
        scope.launch {
            state = state.copy(phase = UpdatePhase.DOWNLOADING, error = null)
            try {
                val apk = withContext(Dispatchers.IO) { downloadApk(appContext, release) }
                downloadedApk = apk
                state = state.copy(phase = UpdatePhase.READY_TO_INSTALL)
                installDownloadedApk(appContext, apk)
            } catch (error: Exception) {
                state = state.copy(
                    phase = UpdatePhase.ERROR,
                    error = error.message ?: error.javaClass.simpleName,
                )
            }
        }
    }

    fun installDownloadedUpdate(context: Context) {
        val apk = downloadedApk ?: return
        scope.launch { requestSystemInstaller(context.applicationContext, apk) }
    }

    /** Called when the app returns from Android's per-app install-source settings. */
    fun onActivityResumed(context: Context) {
        if (!waitingForInstallPermission) return
        waitingForInstallPermission = false
        val apk = downloadedApk ?: return
        if (context.packageManager.canRequestPackageInstalls()) {
            launchSystemInstaller(context.applicationContext, apk)
        } else {
            state = state.copy(phase = UpdatePhase.READY_TO_INSTALL)
        }
    }

    private suspend fun installDownloadedApk(context: Context, apk: File) {
        state = state.copy(phase = UpdatePhase.INSTALLING, error = null)
        val installedWithRoot = withContext(Dispatchers.IO) { tryRootInstall(apk) }
        if (installedWithRoot) {
            state = state.copy(phase = UpdatePhase.INSTALLED)
            return
        }

        requestSystemInstaller(context, apk)
    }

    private fun requestSystemInstaller(context: Context, apk: File) {
        if (!context.packageManager.canRequestPackageInstalls()) {
            waitingForInstallPermission = true
            state = state.copy(phase = UpdatePhase.AWAITING_INSTALL_PERMISSION)
            try {
                val settingsIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + context.packageName),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(settingsIntent)
            } catch (error: Exception) {
                waitingForInstallPermission = false
                state = state.copy(
                    phase = UpdatePhase.ERROR,
                    error = error.message ?: error.javaClass.simpleName,
                )
            }
            return
        }
        launchSystemInstaller(context, apk)
    }

    private fun launchSystemInstaller(context: Context, apk: File) {
        try {
            val uri = FileProvider.getUriForFile(
                context,
                context.packageName + ".fileprovider",
                apk,
            )
            val installIntent = Intent(Intent.ACTION_INSTALL_PACKAGE)
                .setDataAndType(uri, APK_MIME_TYPE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(installIntent)
            state = state.copy(phase = UpdatePhase.INSTALLER_OPENED)
        } catch (error: Exception) {
            state = state.copy(
                phase = UpdatePhase.ERROR,
                error = error.message ?: error.javaClass.simpleName,
            )
        }
    }

    private fun fetchLatestRelease(context: Context): UpdateRelease? {
        var mirrorFailure: Exception? = null
        try {
            return parseLatestRelease(readReleaseJson(MIRROR_RELEASE_API), context)
        } catch (error: Exception) {
            mirrorFailure = error
        }

        try {
            return parseLatestRelease(readReleaseJson(OFFICIAL_RELEASE_API), context)
        } catch (error: Exception) {
            throw IllegalStateException(
                "Release check failed on the mirror and GitHub: " + (error.message ?: error.javaClass.simpleName),
                mirrorFailure ?: error,
            )
        }
    }

    private fun readReleaseJson(apiUrl: String): JSONObject {
        val connection = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "Galaxy-Watch-Helper-Android")
        }
        try {
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("GitHub returned HTTP " + connection.responseCode)
            }
            return JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        } finally {
            connection.disconnect()
        }
    }

    private fun parseLatestRelease(json: JSONObject, context: Context): UpdateRelease? {
        if (json.optBoolean("draft") || json.optBoolean("prerelease")) {
            throw IllegalStateException("Latest GitHub release is not stable")
        }
        val tag = json.optString("tag_name").takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Release tag is missing")
        val currentVersion = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
        if (!isVersionNewer(tag, currentVersion)) return null

        val assets = json.optJSONArray("assets") ?: throw IllegalStateException("Release APK is missing")
        for (index in 0 until assets.length()) {
            val asset = assets.optJSONObject(index) ?: continue
            val name = asset.optString("name")
            val sourceUrl = asset.optString("browser_download_url")
            if (!name.endsWith(".apk", ignoreCase = true)) continue
            val mirrorUrl = toMirrorAssetUrl(sourceUrl)
                ?: throw IllegalStateException("Unsupported release APK URL")
            val officialUrl = toOfficialAssetUrl(sourceUrl)
                ?: throw IllegalStateException("Unsupported release APK URL")
            return UpdateRelease(
                version = tag,
                title = json.optString("name").ifBlank { tag },
                notes = json.optString("body"),
                pageUrl = json.optString("html_url").ifBlank { RELEASE_PAGE },
                apkUrl = mirrorUrl,
                fallbackApkUrl = officialUrl,
            )
        }
        throw IllegalStateException("Release APK is missing")
    }

    private fun toMirrorAssetUrl(url: String): String? = when {
        url.startsWith(MIRROR_GITHUB_BASE + "/") -> url
        url.startsWith(OFFICIAL_GITHUB_BASE + "/") -> url.replaceFirst(OFFICIAL_GITHUB_BASE, MIRROR_GITHUB_BASE)
        else -> null
    }

    private fun toOfficialAssetUrl(url: String): String? = when {
        url.startsWith(OFFICIAL_GITHUB_BASE + "/") -> url
        url.startsWith(MIRROR_GITHUB_BASE + "/") -> url.replaceFirst(MIRROR_GITHUB_BASE, OFFICIAL_GITHUB_BASE)
        else -> null
    }

    private fun isVersionNewer(remote: String, current: String): Boolean {
        val remoteParts = Regex("\\d+").findAll(remote).mapNotNull { it.value.toIntOrNull() }.toList()
        val currentParts = Regex("\\d+").findAll(current).mapNotNull { it.value.toIntOrNull() }.toList()
        if (remoteParts.isEmpty() || currentParts.isEmpty()) {
            throw IllegalStateException("Could not parse the installed or release version")
        }
        for (index in 0 until maxOf(remoteParts.size, currentParts.size)) {
            val remotePart = remoteParts.getOrElse(index) { 0 }
            val currentPart = currentParts.getOrElse(index) { 0 }
            if (remotePart != currentPart) return remotePart > currentPart
        }
        return false
    }

    private fun downloadApk(context: Context, release: UpdateRelease): File {
        val directory = File(context.cacheDir, "updates")
        if (!directory.exists() && !directory.mkdirs()) throw IllegalStateException("Could not create update cache")
        val safeVersion = release.version.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val apk = File(directory, "Galaxy-Watch-Helper-" + safeVersion + ".apk")
        var lastFailure: Exception? = null
        for (url in listOf(release.apkUrl, release.fallbackApkUrl).distinct()) {
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 60_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Galaxy-Watch-Helper-Android")
            }
            try {
                if (connection.responseCode !in 200..299) {
                    throw IllegalStateException("APK download failed with HTTP " + connection.responseCode)
                }
                connection.inputStream.use { input -> apk.outputStream().use { output -> input.copyTo(output) } }
                if (apk.length() == 0L) throw IllegalStateException("Downloaded APK is empty")
                return apk
            } catch (error: Exception) {
                lastFailure = error
                apk.delete()
            } finally {
                connection.disconnect()
            }
        }
        throw IllegalStateException(
            "APK download failed from the mirror and GitHub: " + (lastFailure?.message ?: "unknown error"),
            lastFailure,
        )
    }

    private fun tryRootInstall(apk: File): Boolean {
        val rootCheck = runRootCommand("id -u", timeoutSeconds = 5)
        if (rootCheck.first != 0 || rootCheck.second.trim() != "0") return false
        val installResult = runRootCommand("pm install -r " + shellQuote(apk.absolutePath), timeoutSeconds = 180)
        return installResult.first == 0 && installResult.second.contains("Success", ignoreCase = true)
    }

    private fun runRootCommand(command: String, timeoutSeconds: Long): Pair<Int, String> {
        val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        return try {
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                -1 to process.inputStream.bufferedReader().use { it.readText() }
            } else {
                process.exitValue() to process.inputStream.bufferedReader().use { it.readText() }
            }
        } finally {
            process.destroy()
        }
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
