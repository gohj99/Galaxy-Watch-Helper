package com.gohj99.galaxywatchhelper.utils

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.gohj99.galaxywatchhelper.R
import com.gohj99.galaxywatchhelper.runtime.GitHubHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class WebViewStatus(
    val hasRoot: Boolean = false,
    val installed: Boolean = false,
    val pending: Boolean = false,
    val protocolSupported: Boolean = false,
    val requestedMode: String = "basic",
    val bootMode: String = "pending",
    val dataProvider: Boolean = false,
    val disabled: Boolean = false,
    val details: String = "",
)

enum class WebViewInstallStage {
    CHECKING, CONNECTING, DOWNLOADING, VERIFYING, COPYING, INSTALLING, CONFIGURING,
}

data class WebViewInstallProgress(
    val stage: WebViewInstallStage,
    val downloadedBytes: Long = 0,
    val totalBytes: Long? = null,
) {
    val fraction: Float?
        get() = totalBytes?.takeIf { it > 0 }?.let {
            (downloadedBytes.toDouble() / it).toFloat().coerceIn(0f, 1f)
        }
}

/** Downloads the module from its repository; all WebView binaries stay in that module. */
object WebViewManager {
    private const val ACTIVE = "/data/adb/modules/wearos_webview"
    private const val PENDING = "/data/adb/modules_update/wearos_webview"
    private const val KSU = "/data/adb/ksud"
    var status by mutableStateOf(WebViewStatus())
        private set
    var busy by mutableStateOf(false)
        private set
    var notice by mutableStateOf("")
        private set
    var installProgress by mutableStateOf<WebViewInstallProgress?>(null)
        private set

    suspend fun refresh() {
        status = withContext(Dispatchers.IO) { readStatus() }
    }

    suspend fun install(context: Context) = operation(context) {
        progress(WebViewInstallStage.CHECKING)
        val module = latestModule()
        val expected = WebViewModuleContract.checksum(
            readText(module.checksumUrl, 64 * 1024), module.name,
        )
        val cache = File(context.cacheDir, "webview-module.zip")
        val rootZip = "/data/local/tmp/gwh-webview-${android.os.Process.myPid()}.zip"
        try {
            download(module.url, cache, module.size)
            progress(WebViewInstallStage.VERIFYING)
            check(cache.inputStream().use { input ->
                val hash = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    hash.update(buffer, 0, count)
                }
                hash.digest().joinToString("") { "%02x".format(it) }
            } == expected) { "Downloaded module checksum mismatch" }
            val metadata = WebViewModuleContract.inspect(cache)
            progress(WebViewInstallStage.COPYING)
            checked("id -u").also { check(it.trim() == "0") { "Root is required" } }
            // The streaming copy works even when root cannot traverse the app's private cache.
            upload(cache, rootZip)
            checked("test \"\$(sha256sum ${quote(rootZip)} | cut -d ' ' -f 1)\" = ${quote(expected)}")
            progress(WebViewInstallStage.INSTALLING)
            checked("$KSU module install ${quote(rootZip)}", 240)
            val version = metadata.getProperty("version")
            progress(WebViewInstallStage.CONFIGURING)
            // Configure only the exact newly installed version; never silently use an old module.
            try {
                checked("d=$PENDING; [ -f \"\$d/module.prop\" ] || d=$ACTIVE; " +
                    "test \"\$(sed -n 's/^version=//p' \"\$d/module.prop\")\" = ${quote(version)} && " +
                    "grep -qx 'webviewProtocol=1' \"\$d/module.prop\" && sh \"\$d/control.sh\" enhanced")
            } catch (error: Exception) {
                throw IllegalStateException(context.getString(R.string.webview_installed_mode_failed,
                    error.message ?: error.javaClass.simpleName), error)
            }
            context.getString(R.string.webview_installed)
        } finally {
            cache.delete()
            root("rm -f ${quote(rootZip)}")
        }
    }

    suspend fun setEnhanced(context: Context, enabled: Boolean) = operation(context) {
        val mode = if (enabled) "enhanced" else "basic"
        checked("d=$PENDING; [ -f \"\$d/module.prop\" ] || d=$ACTIVE; " +
            "grep -qx 'webviewProtocol=1' \"\$d/module.prop\" && sh \"\$d/control.sh\" $mode")
        context.getString(R.string.webview_mode_saved)
    }

    suspend fun repairProvider(context: Context) = operation(context) {
        checked("sh $ACTIVE/control.sh install-provider", 195)
        context.getString(R.string.webview_provider_repaired)
    }

    suspend fun diagnostics(context: Context) = operation(context) {
        checked("sh $ACTIVE/verify.sh", 45)
    }

    private suspend fun operation(context: Context, action: suspend () -> String) {
        if (busy || !ModuleManager.beginExternalOperation()) return
        busy = true
        notice = ""
        installProgress = null
        try {
            // Accepted installs continue if the settings page is dismissed.
            withContext(NonCancellable) {
                notice = withContext(Dispatchers.IO) { action() }
                installProgress = null
                refresh()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            installProgress = null
            notice = context.getString(R.string.webview_error, error.message ?: error.javaClass.simpleName)
            refresh()
        } finally {
            installProgress = null
            busy = false
            ModuleManager.endExternalOperation()
        }
    }

    private suspend fun progress(stage: WebViewInstallStage, downloaded: Long = 0, total: Long? = null) =
        withContext(Dispatchers.Main) {
            installProgress = WebViewInstallProgress(stage, downloaded, total)
        }

    private fun readStatus(): WebViewStatus {
        val result = root("id -u && " +
            "if [ -f $PENDING/module.prop ]; then d=$PENDING; echo PENDING=1; " +
            "elif [ -f $ACTIVE/module.prop ]; then d=$ACTIVE; else exit 0; fi; " +
            "echo MODULE_INSTALLED=1; cat \"\$d/module.prop\"; " +
            "if grep -qx 'webviewProtocol=1' \"\$d/module.prop\"; then sh \"\$d/control.sh\" status; fi", 25)
        val lines = result.output.lineSequence().toList()
        fun field(name: String) = lines.lastOrNull { it.startsWith("$name=") }?.substringAfter('=')
        return WebViewStatus(
            hasRoot = lines.firstOrNull() == "0",
            installed = field("MODULE_INSTALLED") == "1",
            pending = field("PENDING") == "1",
            protocolSupported = field("webviewProtocol") == "1",
            requestedMode = field("REQUESTED_MODE") ?: "basic",
            bootMode = field("BOOT_MODE") ?: "pending",
            dataProvider = field("PROVIDER_DATA") == "1",
            disabled = field("MODULE_DISABLED") == "1" || field("MODULE_REMOVING") == "1",
            details = result.output,
        )
    }

    private data class ModuleRelease(val url: String, val name: String, val checksumUrl: String, val size: Long?)

    private fun latestModule(): ModuleRelease {
        val feedError = try {
            // This published asset avoids GitHub's anonymous REST API rate limit.
            val feed = JSONObject(readText(WebViewModuleContract.UPDATE_JSON, 64 * 1024))
            val version = feed.getString("version")
            check(Regex("[0-9]+\\.[0-9]+\\.[0-9]+").matches(version)) { "Invalid module feed version" }
            val name = "WearOS-Webview-$version.zip"
            val source = WebViewModuleContract.assetUrl(feed.getString("zipUrl"))
            check(source.endsWith("/v$version/$name")) { "Module feed version and download differ" }
            return ModuleRelease(source, name, source.substringBeforeLast('/') + "/SHA256SUMS", null)
        } catch (error: Exception) { error }
        // Compatibility with an older Release that does not publish update.json.
        try {
            val release = JSONObject(readText(WebViewModuleContract.RELEASE_API, 1024 * 1024))
            check(!release.optBoolean("draft") && !release.optBoolean("prerelease")) { "No stable module release" }
            val assets = release.getJSONArray("assets")
            var module: ModuleRelease? = null
            var checksumUrl: String? = null
            for (index in 0 until assets.length()) {
                val asset = assets.getJSONObject(index)
                val name = asset.getString("name")
                if (Regex("WearOS-Webview-[A-Za-z0-9._+-]+\\.zip").matches(name)) {
                    check(module == null) { "Release has multiple module ZIPs" }
                    val size = asset.getLong("size")
                    check(size in 1..WebViewModuleContract.MAX_ZIP_BYTES) { "Invalid module size" }
                    module = ModuleRelease(WebViewModuleContract.assetUrl(asset.getString("browser_download_url")), name, "", size)
                }
                if (name == "SHA256SUMS") checksumUrl = WebViewModuleContract.assetUrl(asset.getString("browser_download_url"))
            }
            return checkNotNull(module) { "Release module ZIP missing" }.copy(
                checksumUrl = checkNotNull(checksumUrl) { "Release SHA256SUMS missing" },
            )
        } catch (error: Exception) {
            throw IllegalStateException("Module feed: ${feedError.message}; Release API: ${error.message}", error)
        }
    }

    private fun readText(url: String, limit: Int): String {
        val connection = GitHubHttp.open(url)
        try {
            return connection.inputStream.use { input ->
                val bytes = input.readBytesBounded(limit)
                String(bytes, Charsets.UTF_8)
            }
        } finally { connection.disconnect() }
    }

    private fun java.io.InputStream.readBytesBounded(limit: Int): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = read(buffer)
            if (count < 0) break
            check(output.size() + count <= limit) { "Response is too large" }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private suspend fun download(url: String, file: File, advertisedSize: Long?) {
        progress(WebViewInstallStage.CONNECTING)
        val connection = GitHubHttp.open(url)
        try {
            val expectedSize = advertisedSize ?: connection.contentLengthLong.takeIf { it > 0 }
            check(expectedSize == null || expectedSize <= WebViewModuleContract.MAX_ZIP_BYTES) { "Invalid module size" }
            var total = 0L
            var lastProgressAt = SystemClock.elapsedRealtime()
            progress(WebViewInstallStage.DOWNLOADING, total, expectedSize)
            connection.inputStream.use { input -> file.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    check(total <= WebViewModuleContract.MAX_ZIP_BYTES && (expectedSize == null || total <= expectedSize)) { "Module exceeds release size" }
                    output.write(buffer, 0, count)
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastProgressAt >= 250) {
                        progress(WebViewInstallStage.DOWNLOADING, total, expectedSize)
                        lastProgressAt = now
                    }
                }
            } }
            check(total > 0 && (expectedSize == null || total == expectedSize)) { "Incomplete module download" }
            progress(WebViewInstallStage.DOWNLOADING, total, expectedSize)
        } finally { connection.disconnect() }
    }

    private data class Result(val code: Int, val output: String)

    private fun checked(command: String, seconds: Long = 30): String {
        val result = root(command, seconds)
        check(result.code == 0) { result.output.ifBlank { "Root command failed (${result.code})" } }
        return result.output
    }

    private fun root(command: String, seconds: Long = 30): Result = try {
        val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        process.outputStream.close()
        val output = StringBuilder()
        val reader = Thread {
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line -> synchronized(output) { if (output.length < 128 * 1024) output.appendLine(line) } }
            }
        }.apply { isDaemon = true; start() }
        val finished = process.waitFor(seconds, TimeUnit.SECONDS)
        if (!finished) process.destroyForcibly()
        reader.join(1000)
        Result(if (finished) process.exitValue() else -1,
            if (finished) synchronized(output) { output.toString().trim() } else "Command timed out")
    } catch (error: Exception) { Result(-1, error.message ?: error.javaClass.simpleName) }

    private fun upload(file: File, destination: String) {
        val process = ProcessBuilder("su", "-c", "umask 077; cat > ${quote(destination)}").redirectErrorStream(true).start()
        try {
            file.inputStream().use { input -> process.outputStream.use { output -> input.copyTo(output) } }
            check(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) { "Could not copy module to installer" }
        } finally { process.destroy() }
    }

    private fun quote(value: String) = "'${value.replace("'", "'\\''")}'"
}
