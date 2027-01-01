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
    val version: String? = null,
    val pending: Boolean = false,
    val protocolSupported: Boolean = false,
    val hasModuleApk: Boolean = false,
    val legacyAutoInstall: Boolean = false,
    val requestedMode: String = "basic",
    val bootMode: String = "pending",
    val dataProvider: Boolean = false,
    val disabled: Boolean = false,
    val details: String = "",
) {
    val canEnable: Boolean
        get() = hasRoot && installed && protocolSupported && hasModuleApk && !disabled
    val enhanced: Boolean
        get() = canEnable && !legacyAutoInstall && requestedMode == "enhanced" && dataProvider

    companion object {
        internal fun parse(output: String): WebViewStatus {
            val lines = output.lines()
            val root = lines.firstOrNull() == "0"
            if (!root || "id=wearos_webview" !in lines) return WebViewStatus(hasRoot = root)
            return WebViewStatus(
                hasRoot = true,
                installed = true,
                version = lines.firstOrNull { it.startsWith("version=") }?.substringAfter('='),
                pending = "PENDING=1" in lines,
                protocolSupported = "webviewProtocol=1" in lines && "CONTROL=1" in lines,
                hasModuleApk = "MODULE_APK=1" in lines,
                legacyAutoInstall = "LEGACY_AUTO=1" in lines,
                requestedMode = if ("REQUESTED_MODE=enhanced" in lines) "enhanced" else "basic",
                bootMode = when {
                    "BOOT_MODE=enhanced" in lines -> "enhanced"
                    "BOOT_MODE=basic" in lines -> "basic"
                    else -> "pending"
                },
                dataProvider = lines.any { it.startsWith("package:/data/app/") && it.endsWith(".apk") },
                disabled = "MODULE_DISABLED=1" in lines,
                details = output,
            )
        }
    }
}

enum class WebViewInstallStage {
    CHECKING, CONNECTING, DOWNLOADING, VERIFYING, COPYING, INSTALLING, CONFIGURING,
}

data class WebViewInstallProgress(
    val stage: WebViewInstallStage,
    val downloadedBytes: Long = 0,
    val totalBytes: Long? = null,
    val version: String? = null,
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
    private const val APK = "system/app/WearOSWebview/WearOSWebview.apk"
    private const val SELECT_MODULE = "d=$ACTIVE; if [ -f $PENDING/module.prop ]; then d=$PENDING; echo PENDING=1; fi; "
    private const val REQUIRE_MODULE = SELECT_MODULE +
        "grep -qx 'id=wearos_webview' \"\$d/module.prop\" && grep -qx 'webviewProtocol=1' \"\$d/module.prop\" && " +
        "[ -s \"\$d/control.sh\" ] && [ -s \"\$d/install-provider.sh\" ] || exit 1; "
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
            download(module, cache)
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
            check(metadata.getProperty("version") == module.version) { "Module version differs from release" }
            progress(WebViewInstallStage.COPYING)
            checked("id -u").also { check(it.trim() == "0") { "Root is required" } }
            // The streaming copy works even when root cannot traverse the app's private cache.
            upload(cache, rootZip)
            checked("test \"\$(sha256sum ${quote(rootZip)} | cut -d ' ' -f 1)\" = ${quote(expected)}")
            progress(WebViewInstallStage.INSTALLING)
            checked("$KSU module install ${quote(rootZip)}", 240)
            progress(WebViewInstallStage.CONFIGURING)
            // Legacy releases run an unconditional installer at boot. Never opt in here.
            try {
                checked(REQUIRE_MODULE +
                    "grep -Fxq ${quote("version=" + module.version)} \"\$d/module.prop\" || exit 1; " +
                    prepareManualInstall(context))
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
        checked(REQUIRE_MODULE +
            "[ ! -e \"\$d/disable\" ] && [ ! -e \"\$d/remove\" ] || exit 1; " +
            (if (enabled) "[ -s \"\$d/$APK\" ] || exit 1; " else "") +
            prepareManualInstall(context) +
            if (enabled) {
                "sh \"\$d/service.sh\" --install && " +
                    "cmd package path --user 0 com.android.webview | grep -q '^package:/data/app/.*[.]apk$' && " +
                    "sh \"\$d/control.sh\" enhanced"
            } else "sh \"\$d/control.sh\" basic", 210)
        context.getString(R.string.webview_mode_saved)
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

    private suspend fun progress(
        stage: WebViewInstallStage, downloaded: Long = 0, total: Long? = null, version: String? = null,
    ) =
        withContext(Dispatchers.Main) {
            installProgress = WebViewInstallProgress(stage, downloaded, total, version)
        }

    // Backport the manual install policy and streaming pm install to known legacy scripts.
    // A previous GWH may already have backed up the original service and saved a mode.
    private fun prepareManualInstall(context: Context): String {
        fun script(id: Int) = context.resources.openRawResource(id).bufferedReader().use {
            it.readText().replace("\r\n", "\n")
        }
        val service = script(R.raw.webview_service)
        val installer = script(R.raw.webview_install_provider)
        val digest = MessageDigest.getInstance("SHA-256").digest(service.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return """
            update_script() {
              if [ ! -e "${'$'}1.original" ]; then cp -p "${'$'}1" "${'$'}1.original" || return 1; fi
              printf '%s' "${'$'}2" > "${'$'}1.new" && chmod 0755 "${'$'}1.new" && mv -f "${'$'}1.new" "${'$'}1"
            }
            hash=${'$'}(sha256sum "${'$'}d/service.sh") || exit 1
            case "${'$'}{hash%% *}" in
              dee66c9415df45dd5aeeb8c4ad701e4fa94b45edf388c68523e1d8de4bee3b0b) policy=automatic ;;
              cfe32da9332305637e0a15143dc38d14490c9d257302a992a544df19935557bb) policy=manual ;;
              $digest) policy=current ;;
              *) grep -qx 'webviewManualProvider=1' "${'$'}d/module.prop" ||
                   { echo 'Unknown WebView boot script. Update the module.'; exit 1; }
                 policy=current ;;
            esac
            hash=${'$'}(sha256sum "${'$'}d/install-provider.sh") || exit 1
            if [ "${'$'}{hash%% *}" = a781ac076a6b8bcd2b4f15c8246fa70801c2fb35322d6d238471a960ff43b468 ]; then
              update_script "${'$'}d/install-provider.sh" ${quote(installer)} || exit 1
            fi
            if [ "${'$'}policy" != current ]; then
              update_script "${'$'}d/service.sh" ${quote(service)} || exit 1
              if [ "${'$'}policy" = automatic ]; then sh "${'$'}d/control.sh" basic || exit 1; fi
            fi
        """.trimIndent() + "\n"
    }

    private fun readStatus(): WebViewStatus {
        val result = root("id -u || exit 1; " + SELECT_MODULE + """
            [ -f "${'$'}d/module.prop" ] || exit 0
            grep -E '^(id|version|webviewProtocol)=' "${'$'}d/module.prop"
            [ -s "${'$'}d/control.sh" ] && [ -s "${'$'}d/install-provider.sh" ] && [ -s "${'$'}d/service.sh" ] && echo CONTROL=1
            [ -s "${'$'}d/$APK" ] && echo MODULE_APK=1
            [ ! -e "${'$'}d/disable" ] && [ ! -e "${'$'}d/remove" ] || echo MODULE_DISABLED=1
            if ! grep -qx 'webviewManualProvider=1' "${'$'}d/module.prop" && [ ! -f "${'$'}d/service.sh.original" ]; then
              echo LEGACY_AUTO=1
            fi
            grep -qx enhanced "${'$'}d/mode" && echo REQUESTED_MODE=enhanced
            if [ "${'$'}d" = "$ACTIVE" ] && [ "${'$'}(cat "${'$'}d/boot-id" 2>/dev/null)" = "${'$'}(cat /proc/sys/kernel/random/boot_id)" ]; then
              echo "BOOT_MODE=${'$'}(cat "${'$'}d/boot-mode")"
            fi
            cmd package path --user 0 com.android.webview 2>/dev/null || true
        """.trimIndent(), 25)
        return WebViewStatus.parse(result.output)
    }

    private data class ModuleRelease(val version: String, val size: Long?) {
        init {
            require(Regex("[0-9]+\\.[0-9]+\\.[0-9]+").matches(version)) { "Invalid module version" }
            require(size == null || size in 1..WebViewModuleContract.MAX_ZIP_BYTES) { "Invalid module size" }
        }
        val name = "WearOS-Webview-$version.zip"
        private val base = "${WebViewModuleContract.RELEASE_PAGE}/download/v$version"
        val url = "$base/$name"
        val checksumUrl = "$base/SHA256SUMS"
    }

    private fun latestModule(): ModuleRelease {
        val feedError = try {
            // This published asset avoids GitHub's anonymous REST API rate limit.
            val feed = JSONObject(readText(WebViewModuleContract.UPDATE_JSON, 64 * 1024))
            val module = ModuleRelease(feed.getString("version"), feed.optLong("zipSize").takeIf { it > 0 })
            check(feed.getString("zipUrl") == module.url) { "Module feed version and download differ" }
            return module
        } catch (error: Exception) { error }
        // Compatibility with an older Release that does not publish update.json.
        try {
            val release = JSONObject(readText(WebViewModuleContract.RELEASE_API, 1024 * 1024))
            check(!release.optBoolean("draft") && !release.optBoolean("prerelease")) { "No stable module release" }
            val tag = release.getString("tag_name")
            val expected = ModuleRelease(tag.removePrefix("v"), null)
            val assets = release.getJSONArray("assets")
            var size: Long? = null
            var hasChecksum = false
            for (index in 0 until assets.length()) {
                val asset = assets.getJSONObject(index)
                val name = asset.getString("name")
                if (name == expected.name) {
                    check(size == null && asset.getString("browser_download_url") == expected.url) { "Invalid release ZIP" }
                    size = asset.getLong("size")
                }
                if (name == "SHA256SUMS") {
                    check(!hasChecksum && asset.getString("browser_download_url") == expected.checksumUrl) { "Invalid release checksum URL" }
                    hasChecksum = true
                }
            }
            check(hasChecksum) { "Release SHA256SUMS missing" }
            return expected.copy(size = checkNotNull(size) { "Release module ZIP missing" })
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

    private suspend fun download(module: ModuleRelease, file: File) {
        progress(WebViewInstallStage.CONNECTING)
        val connection = GitHubHttp.open(module.url)
        try {
            val expectedSize = module.size ?: connection.contentLengthLong.takeIf { it > 0 }
            check(expectedSize == null || expectedSize <= WebViewModuleContract.MAX_ZIP_BYTES) { "Invalid module size" }
            var total = 0L
            var lastProgressAt = SystemClock.elapsedRealtime()
            progress(WebViewInstallStage.DOWNLOADING, total, expectedSize, module.version)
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
                        progress(WebViewInstallStage.DOWNLOADING, total, expectedSize, module.version)
                        lastProgressAt = now
                    }
                }
            } }
            check(total > 0 && (expectedSize == null || total == expectedSize)) { "Incomplete module download" }
            progress(WebViewInstallStage.DOWNLOADING, total, expectedSize, module.version)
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
