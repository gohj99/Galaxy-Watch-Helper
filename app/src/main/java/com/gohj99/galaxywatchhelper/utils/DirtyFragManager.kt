package com.gohj99.galaxywatchhelper.utils

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.system.Os
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

data class DirtyFragStatus(
    val checking: Boolean = true,
    val busy: Boolean = false,
    val compatible: Boolean = false,
    val abi: String = Build.SUPPORTED_ABIS.firstOrNull().orEmpty(),
    val kernel: String = "",
    val manager: String = "",
    val managerCandidates: List<DirtyFragManagerCandidate> = emptyList(),
    val managerConflict: Boolean = false,
    val details: List<String> = emptyList(),
    val blockingReasons: List<String> = emptyList(),
    val log: String = "",
)

data class DirtyFragManagerCandidate(
    val packageName: String,
    val label: String,
    val version: String,
    val libraryPath: String,
    val libraryBytes: Long,
    val librarySha256: String,
)

/**
 * Minimal DirtyFrag bridge for the Wear process.
 *
 * The APK contains separate ARM64 and ARM32 helper/bootstrap payloads. The
 * process chooses the payload and matching Android runtime paths from the
 * device userspace ABI before starting the helper as a separate executable.
 */
object DirtyFragManager {
    private const val SU_MANAGER_NAME = "BakaSU"
    private const val PREFS_NAME = "dfroot"
    private const val PREF_SU_MANAGER = "su_manager"
    private const val PREF_SOFT_REBOOT = "soft_reboot"
    private const val PREF_DISABLE_MODULES = "disable_modules"
    private const val RUN_LOG_NAME = "dirtyfrag-last-run.log"
    private const val HELPER64_ENTRY = "lib/arm64-v8a/libdfroot.so"
    private const val HELPER32_ENTRY = "lib/armeabi-v7a/libdfroot.so"
    private const val BOOTSTRAP_ENTRY = "lib/arm64-v8a/libbootstrap.so"
    private const val BOOTSTRAP32_ENTRY = "lib/armeabi-v7a/libbootstrap.so"
    private const val HELPER_NAME = "gwh-dirtyfrag-helper"
    private const val BOOTSTRAP_NAME = "bootstrap"
    private const val KSUD_NAME = "ksud"
    private val LINKER64_PATHS = listOf(
        "/system/bin/linker64",
        "/apex/com.android.runtime/bin/linker64",
        "/system_ext/bin/linker64",
    )
    private val LINKER32_PATHS = listOf(
        "/system/bin/linker",
        "/apex/com.android.runtime/bin/linker",
        "/system_ext/bin/linker",
    )
    private val CRASH_DUMP64_PATHS = listOf(
        "/apex/com.android.runtime/bin/crash_dump64",
        "/system/bin/crash_dump64",
        "/system_ext/bin/crash_dump64",
    )
    private val CRASH_DUMP32_PATHS = listOf(
        "/apex/com.android.runtime/bin/crash_dump32",
        "/system/bin/crash_dump32",
        "/system_ext/bin/crash_dump32",
    )
    private val LIBCXX64_PATHS = listOf(
        "/system/lib64/libc++.so",
        "/system_ext/lib64/libc++.so",
        "/product/lib64/libc++.so",
        "/vendor/lib64/libc++.so",
        "/odm/lib64/libc++.so",
        "/apex/com.android.runtime/lib64/bionic/libc++.so",
    )
    private val LIBCXX32_PATHS = listOf(
        "/system/lib/libc++.so",
        "/system_ext/lib/libc++.so",
        "/product/lib/libc++.so",
        "/vendor/lib/libc++.so",
        "/odm/lib/libc++.so",
        "/apex/com.android.runtime/lib/bionic/libc++.so",
    )
    private val VENDOR_TARGET_PATHS = listOf(
        "/vendor/lib64/libbinderdebug.so",
        "/vendor/lib64/libstagefrighthw.so",
        "/vendor/lib64/libstagefright_aidl_bufferpool2.so",
        "/odm/lib64/libbinderdebug.so",
        "/odm/lib64/libstagefrighthw.so",
        "/odm/lib64/libstagefright_aidl_bufferpool2.so",
    )
    private val VENDOR_TARGET32_PATHS = listOf(
        "/vendor/lib/libbinderdebug.so",
        "/vendor/lib/libstagefrighthw.so",
        "/vendor/lib/libstagefright_aidl_bufferpool2.so",
        "/odm/lib/libbinderdebug.so",
        "/odm/lib/libstagefrighthw.so",
        "/odm/lib/libstagefright_aidl_bufferpool2.so",
    )

    var status by mutableStateOf(DirtyFragStatus())
        private set

    suspend fun refresh(context: Context) {
        status = withContext(Dispatchers.IO) {
            probe(context.applicationContext).copy(log = readRunLog(context.applicationContext))
        }
    }

    suspend fun selectManager(context: Context, packageName: String) {
        val appContext = context.applicationContext
        val refreshed = withContext(Dispatchers.IO) {
            val candidates = findSuManagers(appContext)
            if (candidates.none { it.applicationInfo.packageName == packageName }) return@withContext null
            val deContext = appContext.createDeviceProtectedStorageContext()
            val saved = deContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putString(PREF_SU_MANAGER, packageName)
                .commit()
            if (!saved) return@withContext null
            probe(appContext)
        }
        if (refreshed != null) status = refreshed.copy(log = status.log)
    }

    suspend fun run(context: Context) {
        if (status.busy) return
        status = status.copy(busy = true, log = "")
        val result = withContext(Dispatchers.IO) {
            val output = StringBuilder()
            fun appendLine(line: String) {
                output.append(line).append('\n')
                persistRunLogLine(context.applicationContext, line)
                status = status.copy(log = output.toString())
            }

            try {
                resetRunLog(context.applicationContext)
                appendLine("=== run started ${java.time.Instant.now()} ===")
                val probe = probe(context.applicationContext)
                appendLine("=== preflight ===")
                probe.details.forEach(::appendLine)
                if (!probe.compatible) {
                    appendLine("blocked by preflight checks")
                    return@withContext output.toString()
                }
                if (File("/dev/df").exists()) {
                    appendLine("This boot has already consumed the DirtyFrag hook. Reboot before retrying.")
                    return@withContext output.toString()
                }
                val manager = findSuManager(context, probe.manager)
                    ?: run {
                        appendLine("$SU_MANAGER_NAME manager with libksud.so was not found.")
                        return@withContext output.toString()
                    }
                val staged = stageRuntime(context, manager)
                appendLine("Selected manager: ${manager.packageName}")
                appendLine("ksud source: ${staged.source.absolutePath} (${staged.source.length()} bytes)")
                appendLine("ksud SHA-256: ${staged.sourceSha256}")
                appendLine("Staged ksud at: ${staged.destination.absolutePath}")

                val deContext = context.createDeviceProtectedStorageContext()
                val prefsSaved = deContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                    .putString(PREF_SU_MANAGER, manager.packageName)
                    .putBoolean(PREF_SOFT_REBOOT, false)
                    /* Load the KernelSU core for temporary root while keeping
                     * third party modules out of the first boot. Modules can
                     * install hooks that are unrelated to DirtyFrag and make
                     * a kernel compatibility failure look like a root crash. */
                    .putBoolean(PREF_DISABLE_MODULES, true)
                    .commit()
                check(prefsSaved) { "Failed to persist BakaSU bootstrap settings." }

                val ipsec = context.getSystemService(Context.IPSEC_SERVICE) as? android.net.IpSecManager
                    ?: return@withContext "IpSecManager is unavailable."
                val encap = ipsec.openUdpEncapsulationSocket()
                try {
                    val loopback = java.net.InetAddress.getByName("127.0.0.1")
                    val spi = ipsec.allocateSecurityParameterIndex(loopback)
                    try {
                        val key = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
                        val sender = java.net.DatagramSocket().use { it.localPort }
                        val transform = android.net.IpSecTransform.Builder(context)
                            .setEncryption(android.net.IpSecAlgorithm(android.net.IpSecAlgorithm.CRYPT_AES_CBC, key))
                            .setIpv4Encapsulation(encap, sender)
                            .buildTransportModeTransform(loopback, spi)
                        try {
                            val use64 = Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()
                            val helperEntry = if (use64) HELPER64_ENTRY else HELPER32_ENTRY
                            val linkerPaths = if (use64) LINKER64_PATHS else LINKER32_PATHS
                            val crashDumpPaths = if (use64) CRASH_DUMP64_PATHS else CRASH_DUMP32_PATHS
                            val libcxxPaths = if (use64) LIBCXX64_PATHS else LIBCXX32_PATHS
                            val helper = stageApkBinary(context, helperEntry, HELPER_NAME)
                            val command = mutableListOf<String>()
                            val linker = firstExisting(linkerPaths)
                                ?: error("matching Android linker was not found")
                            val crashDump = firstExisting(crashDumpPaths)
                                ?: error("matching crash_dump was not found")
                            val libcxx = firstExisting(libcxxPaths)
                                ?: error("matching libc++.so was not found")
                            command += linker.absolutePath
                            command += helper.absolutePath
                            command += listOf(
                                "--encap-port", encap.port.toString(),
                                "--sender-port", sender.toString(),
                                "--spi", java.lang.Integer.toUnsignedString(spi.spi),
                                "--aes-key", key.toHex(),
                                "--crash-dump", crashDump.absolutePath,
                                "--libcxx", libcxx.absolutePath,
                            )
                            appendLine("Launching ${if (use64) "ARM64" else "ARM32"} helper.")
                            val process = ProcessBuilder(command)
                                .redirectErrorStream(true)
                                .start()
                            process.inputStream.bufferedReader().useLines { lines ->
                                lines.forEach { line ->
                                    appendLine(line)
                                }
                            }
                            val rc = process.waitFor()
                            appendLine("helper exit: $rc")
                            if (rc >= 128) {
                                appendLine("helper terminated by signal ${rc - 128}")
                            }
                            /* The app itself may not yet have a granted su
                             * policy, so `su -c id` can fail immediately after
                             * ksud starts even though the temporary root is
                             * active. The native helper's success markers are
                             * the authoritative result of this run. */
                            val bootstrapStarted = rc == 0 &&
                                output.contains("ksud start: SUCCESS") &&
                                output.contains("kernel module: launching bootstrap")
                            appendLine(if (rootAvailable()) {
                                "Root is available."
                            } else if (bootstrapStarted) {
                                "BakaSU late-load started; kernel root is not confirmed."
                            } else {
                                "Root was not detected."
                            })
                        } finally {
                            transform.close()
                        }
                    } finally {
                        spi.close()
                    }
                } finally {
                    encap.close()
                }
            } catch (error: Exception) {
                appendLine(error.message ?: error.javaClass.simpleName)
            }
            output.toString()
        }
        val refreshed = withContext(Dispatchers.IO) { probe(context.applicationContext) }
        status = refreshed.copy(log = result)
    }

    private fun probe(context: Context): DirtyFragStatus {
        val kernel = readKernelRelease()
        val managerCandidates = findSuManagers(context)
        val deContext = context.createDeviceProtectedStorageContext()
        val savedManager = deContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(PREF_SU_MANAGER, null)
        val selectedManager = managerCandidates.firstOrNull { it.applicationInfo.packageName == savedManager }
            ?: managerCandidates.singleOrNull()
        val details = mutableListOf<String>()
        details += "ABI: ${Build.SUPPORTED_ABIS.joinToString() }"
        details += "Kernel: ${kernel.ifBlank { "unknown" }}"
        val linker = firstExisting(LINKER64_PATHS)
        val crashDump = firstExisting(CRASH_DUMP64_PATHS)
        val libcxx = firstExisting(LIBCXX64_PATHS)
        val vendor = firstExistingFile(VENDOR_TARGET_PATHS)
        val has64Userspace = Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()
        val linker32 = firstExisting(LINKER32_PATHS)
        val crashDump32 = firstExisting(CRASH_DUMP32_PATHS)
        val libcxx32 = firstExisting(LIBCXX32_PATHS)
        val vendor32 = firstExistingFile(VENDOR_TARGET32_PATHS)
        val kmi = isSupportedKmi(kernel)
        val blockingReasons = mutableListOf<String>()
        if (!kmi) {
            blockingReasons += "Kernel KMI is not recognized from: ${kernel.ifBlank { "unknown" }}"
            details += "Kernel KMI is outside the embedded DirtyFrag module table."
            details += "Supported lines: android12/13-5.10, android13/14-5.15, android14-6.1, android15-6.6, android16-6.12, android17-6.18."
        }
        // The vendor target is opened through crash_dump by the helper. It
        // does not need to be readable by the Java process during preflight.
        val runtime64Ready = has64Userspace && linker != null && crashDump != null && libcxx != null
        val runtime32Ready = !has64Userspace && linker32 != null && crashDump32 != null && libcxx32 != null
        val runtimeReady = if (has64Userspace) runtime64Ready else runtime32Ready
        if (!runtimeReady) {
            if (has64Userspace) {
                if (linker == null) blockingReasons += "Missing 64-bit Android linker"
                if (crashDump == null) blockingReasons += "Missing crash_dump64"
                if (libcxx == null) blockingReasons += "Missing 64-bit libc++.so"
            } else {
                if (linker32 == null) blockingReasons += "Missing 32-bit Android linker"
                if (crashDump32 == null) blockingReasons += "Missing crash_dump32"
                if (libcxx32 == null) blockingReasons += "Missing 32-bit libc++.so"
            }
        }
        if (runtime64Ready) details += "Using ARM64 helper payload."
        else if (runtime32Ready) details += "Using ARM32 helper payload."
        else if (!has64Userspace) details += "Device exposes only 32-bit userspace, but the required ARM32 runtime paths are incomplete."
        else details += "64-bit userspace is present, but the required runtime paths are incomplete."
        if (!has64Userspace && linker32 != null) details += "32-bit linker found: ${linker32.absolutePath}"
        if (!has64Userspace && crashDump32 != null) details += "32-bit crash_dump found: ${crashDump32.absolutePath}"
        if (!has64Userspace && libcxx32 != null) details += "32-bit libc++ found: ${libcxx32.absolutePath}"
        if (!has64Userspace && vendor32 != null) details += "32-bit vendor target found: ${vendor32.absolutePath}"
            else if (!has64Userspace) details += "Vendor target lookup deferred to native helper."
        if (has64Userspace) {
            if (linker == null) details += "64-bit linker was not found in the system or runtime APEX paths."
            else details += "linker64: ${linker.absolutePath}"
            if (crashDump == null) details += "crash_dump64 was not found in the system or runtime APEX paths."
            else details += "crash_dump64: ${crashDump.absolutePath}"
            if (libcxx == null) details += "64-bit libc++.so was not found in system, product, vendor, odm, or runtime APEX paths."
            else details += "libc++: ${libcxx.absolutePath}"
            if (vendor == null) details += "No supported 64-bit vendor target was found in vendor or odm paths."
            else details += "vendor target: ${vendor.absolutePath}"
            if (vendor == null) details += "Vendor target lookup deferred to native helper."
        }
        if (managerCandidates.isEmpty()) {
            blockingReasons += "$SU_MANAGER_NAME manager or libksud.so was not found"
            details += "$SU_MANAGER_NAME manager with libksud.so is missing."
        } else {
            managerCandidates.forEach { found ->
                details += "BakaSU candidate: ${found.candidate.label} (${found.applicationInfo.packageName}), " +
                    "libksud.so ${found.candidate.libraryBytes} bytes, SHA-256 ${found.candidate.librarySha256}, " +
                    "at ${found.candidate.libraryPath}"
            }
            if (managerCandidates.size > 1) {
                details += "Multiple BakaSU managers found; execution will use the selected manager only."
            }
            if (selectedManager == null) {
                blockingReasons += "Select a BakaSU manager with libksud.so"
            } else {
                val candidate = selectedManager.candidate
                details += "Selected $SU_MANAGER_NAME manager: ${candidate.label} (${selectedManager.applicationInfo.packageName})"
            }
        }
        if (selectedManager != null) {
            val managerInfo = runCatching {
                context.packageManager.getPackageInfo(selectedManager.applicationInfo.packageName, 0)
            }.getOrNull()
            if (managerInfo != null) {
                details += "$SU_MANAGER_NAME version: ${managerInfo.versionName} (${managerInfo.longVersionCode})"
            }
            val ksud = findKsudLibrary(selectedManager.applicationInfo)
            if (ksud != null) {
                details += "$SU_MANAGER_NAME libksud.so: ${ksud.absolutePath} (${ksud.length()} bytes)"
            } else {
                details += "$SU_MANAGER_NAME libksud.so: missing"
            }
        }
        return DirtyFragStatus(
            checking = false,
            compatible = blockingReasons.isEmpty(),
            abi = Build.SUPPORTED_ABIS.joinToString(),
            kernel = kernel,
            manager = selectedManager?.applicationInfo?.packageName.orEmpty(),
            managerCandidates = managerCandidates.map { it.candidate },
            managerConflict = managerCandidates.size > 1,
            details = details,
            blockingReasons = blockingReasons,
        )
    }

    private data class InstalledManager(
        val applicationInfo: ApplicationInfo,
        val candidate: DirtyFragManagerCandidate,
    )

    private fun findSuManagers(context: Context): List<InstalledManager> = runCatching {
        context.packageManager.getInstalledApplications(0)
            .asSequence()
            .filterNot { it.packageName == context.packageName }
            .mapNotNull { app ->
                val ksud = findKsudLibrary(app) ?: return@mapNotNull null
                val info = runCatching { context.packageManager.getPackageInfo(app.packageName, 0) }.getOrNull()
                val label = runCatching { context.packageManager.getApplicationLabel(app).toString() }
                    .getOrDefault(app.packageName)
                InstalledManager(
                    app,
                    DirtyFragManagerCandidate(
                        packageName = app.packageName,
                        label = label,
                        version = info?.versionName.orEmpty(),
                        libraryPath = ksud.absolutePath,
                        libraryBytes = ksud.length(),
                        librarySha256 = sha256(ksud),
                    ),
                )
            }
            .sortedWith(compareBy<InstalledManager> { it.candidate.label.lowercase() }
                .thenBy { it.applicationInfo.packageName })
            .toList()
    }.getOrDefault(emptyList())

    private fun findSuManager(context: Context, packageName: String): ApplicationInfo? {
        if (packageName.isBlank()) return null
        return runCatching { context.packageManager.getApplicationInfo(packageName, 0) }
            .getOrNull()
            ?.takeIf { findKsudLibrary(it) != null }
    }

    private data class StagedRuntime(val source: File, val destination: File, val sourceSha256: String)

    private fun stageRuntime(context: Context, manager: ApplicationInfo): StagedRuntime {
        val de = context.createDeviceProtectedStorageContext()
        val root = de.filesDir.parentFile ?: error("device protected storage unavailable")
        val ksud = findKsudLibrary(manager)
            ?: error("$SU_MANAGER_NAME libksud.so was not found")
        val stagedKsud = File(root, KSUD_NAME)
        copyFile(ksud, stagedKsud)
        val bootstrapEntry = if (Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()) {
            BOOTSTRAP_ENTRY
        } else {
            BOOTSTRAP32_ENTRY
        }
        copyFile(stageApkBinary(context, bootstrapEntry, BOOTSTRAP_NAME), File(root, BOOTSTRAP_NAME))
        return StagedRuntime(ksud, stagedKsud, sha256(ksud))
    }

    private fun sha256(file: File): String = file.inputStream().buffered().use { input ->
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
        digest.digest().joinToString("") { byte -> "%02x".format(byte) }
    }

    private fun findKsudLibrary(manager: ApplicationInfo): File? {
        val appRoot = File(manager.sourceDir).parentFile
        val candidates = listOfNotNull(
            File(manager.nativeLibraryDir, "libksud.so"),
            appRoot?.resolve("lib/arm/libksud.so"),
            appRoot?.resolve("lib/armeabi-v7a/libksud.so"),
            appRoot?.resolve("lib/arm64/libksud.so"),
            appRoot?.resolve("lib/arm64-v8a/libksud.so"),
        )
        return candidates.firstOrNull { it.isFile && it.canRead() }
    }

    private fun stageApkBinary(context: Context, entryName: String, name: String): File {
        val target = File(context.filesDir, name)
        ZipFile(context.applicationInfo.sourceDir).use { zip ->
            val entry = zip.getEntry(entryName) ?: error("APK does not contain $entryName")
            zip.getInputStream(entry).use { input ->
                FileOutputStream(target).use { output -> input.copyTo(output) }
            }
        }
        check(target.setExecutable(true, false)) { "Cannot mark $name executable" }
        return target
    }

    private fun copyFile(source: File, target: File) {
        check(source.isFile) { "Missing ${source.absolutePath}" }
        source.inputStream().use { input -> FileOutputStream(target).use { output -> input.copyTo(output) } }
        check(target.setExecutable(true, false)) { "Cannot mark ${target.name} executable" }
    }

    private fun resetRunLog(context: Context) {
        try {
            FileOutputStream(File(context.filesDir, RUN_LOG_NAME), false).use { output ->
                output.write("".toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
        } catch (_: Exception) {
            // Logging must never block the root flow.
        }
    }

    private fun persistRunLogLine(context: Context, line: String) {
        try {
            FileOutputStream(File(context.filesDir, RUN_LOG_NAME), true).use { output ->
                output.write((line + "\n").toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
        } catch (_: Exception) {
            // Logging must never block the root flow.
        }
    }

    private fun readRunLog(context: Context): String = try {
        File(context.filesDir, RUN_LOG_NAME).takeIf { it.isFile }?.readText()?.takeLast(16_000).orEmpty()
    } catch (_: Exception) {
        ""
    }

    private fun readKernelRelease(): String = try {
        File("/proc/sys/kernel/osrelease").readText().trim()
    } catch (_: Exception) {
        try {
            Os.uname().release
        } catch (_: Exception) {
            System.getProperty("os.version").orEmpty()
        }
    }

    private fun firstExisting(paths: List<String>): File? {
        paths.asSequence().map(::File).firstOrNull { it.isFile && it.canRead() }?.let { return it }

        // Some builds expose only a versioned runtime APEX directory and omit
        // the stable com.android.runtime symlink. Search those directories too.
        val apexSuffixes = paths.mapNotNull { path ->
            path.removePrefix("/apex/com.android.runtime/").takeIf { it != path }
        }
        return File("/apex").listFiles().orEmpty()
            .asSequence()
            .filter { it.isDirectory && it.name.startsWith("com.android.runtime") }
            .flatMap { apex -> apexSuffixes.asSequence().map { suffix -> File(apex, suffix) } }
            .firstOrNull { it.isFile && it.canRead() }
    }

    private fun firstExistingFile(paths: List<String>): File? {
        paths.asSequence().map(::File).firstOrNull { it.isFile }?.let { return it }

        val apexSuffixes = paths.mapNotNull { path ->
            path.removePrefix("/apex/com.android.runtime/").takeIf { it != path }
        }
        return File("/apex").listFiles().orEmpty()
            .asSequence()
            .filter { it.isDirectory && it.name.startsWith("com.android.runtime") }
            .flatMap { apex -> apexSuffixes.asSequence().map { suffix -> File(apex, suffix) } }
            .firstOrNull { it.isFile }
    }

    private fun isSupportedKmi(kernel: String): Boolean {
        // GKI releases are seen in both forms used by vendor kernels, for
        // example android15-6.6.89 and 6.6.89-android15-.... The native
        // helper already parses the numeric kernel prefix and Android token
        // independently, so the UI probe must do the same.
        val version = Regex("^(\\d+)\\.(\\d+)").find(kernel) ?: return false
        val kmi = Regex("android(\\d+)").find(kernel)
            ?.groupValues?.get(1)?.toIntOrNull() ?: return false
        val major = version.groupValues[1].toIntOrNull() ?: return false
        val minor = version.groupValues[2].toIntOrNull() ?: return false
        return when (major to minor) {
            5 to 10 -> kmi == 12 || kmi == 13
            5 to 15 -> kmi == 13 || kmi == 14
            6 to 1 -> kmi == 14
            6 to 6 -> kmi == 15
            6 to 12 -> kmi == 16
            6 to 18 -> kmi == 17
            else -> false
        }
    }

    private fun rootAvailable(): Boolean = try {
        val process = ProcessBuilder("su", "-c", "id -u").redirectErrorStream(true).start()
        process.inputStream.bufferedReader().use { it.readText().trim() }
        process.waitFor() == 0
    } catch (_: Exception) {
        false
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
