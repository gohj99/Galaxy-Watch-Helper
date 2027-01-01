package com.gohj99.galaxywatchhelper.utils

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.gohj99.galaxywatchhelper.R
import com.gohj99.galaxywatchhelper.documents.GwhDocuments
import com.gohj99.galaxywatchhelper.documents.RootDocumentBackend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal data class DocumentsProviderStatus(val enabled: Boolean = false, val hasRoot: Boolean = false,
    val systemHooked: Boolean = false, val handledRequest: Boolean = false)

internal object DocumentsProviderManager {
    var status by mutableStateOf(DocumentsProviderStatus()); private set
    var busy by mutableStateOf(false); private set
    var notice by mutableStateOf(""); private set

    suspend fun refresh(context: Context) {
        try {
            ModuleManager.refreshStatus(context)
            status = withContext(Dispatchers.IO) {
                val enabled = GwhDocuments.enabled(context)
                val alias = ComponentName(GwhDocuments.PACKAGE, GwhDocuments.ALIAS)
                val desired = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                if (context.packageManager.getComponentEnabledSetting(alias) != desired) {
                    context.packageManager.setComponentEnabledSetting(alias, desired, PackageManager.DONT_KILL_APP)
                }
                val marker = Settings.Global.getString(context.contentResolver, GwhDocuments.HOOK_MARKER).orEmpty()
                DocumentsProviderStatus(enabled, ModuleManager.status.hasRoot,
                    ModuleManager.status.systemHooked,
                    HookRuntimeStatus.isCurrentSystemMarker(context, marker, bootTolerance = 0))
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            status = DocumentsProviderStatus(enabled = GwhDocuments.enabled(context))
            notice = context.getString(R.string.documents_error, error.message ?: error.javaClass.simpleName)
        }
    }

    suspend fun setEnabled(context: Context, enabled: Boolean) = operation(context) {
        val alias = ComponentName(GwhDocuments.PACKAGE, GwhDocuments.ALIAS)
        val previousAlias = context.packageManager.getComponentEnabledSetting(alias)
        val previous = GwhDocuments.enabled(context)
        try {
            checked("settings put global ${GwhDocuments.ENABLED} ${if (enabled) 1 else 0}")
            check(GwhDocuments.enabled(context) == enabled) { "File provider setting readback failed" }
            context.packageManager.setComponentEnabledSetting(alias,
                if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP)
        } catch (error: Exception) {
            runCatching { checked("settings put global ${GwhDocuments.ENABLED} ${if (previous) 1 else 0}") }
            runCatching { context.packageManager.setComponentEnabledSetting(alias, previousAlias, PackageManager.DONT_KILL_APP) }
            throw error
        }
        context.contentResolver.notifyChange(DocumentsContract.buildRootsUri(GwhDocuments.AUTHORITY), null)
        context.getString(if (enabled) R.string.documents_enabled_notice else R.string.documents_disabled_notice)
    }

    suspend fun checkProvider(context: Context) = operation(context) {
        RootDocumentBackend.stat(context, GwhDocuments.ROOT_DOCUMENT)
        context.getString(R.string.documents_check_ok)
    }

    suspend fun revokeGrants(context: Context) = operation(context) {
        context.revokeUriPermission("content://${GwhDocuments.AUTHORITY}".toUri(),
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        context.getString(R.string.documents_revoked)
    }

    fun openFiles(context: Context) {
        // Invoked from the settings Activity: retain its Wear task and back navigation.
        context.startActivity(Intent(Intent.ACTION_MAIN)
            .setComponent(ComponentName(GwhDocuments.PACKAGE, GwhDocuments.ACTIVITY)))
    }

    private suspend fun operation(context: Context, action: () -> String) {
        if (busy || !ModuleManager.beginExternalOperation()) return
        busy = true; notice = ""
        try {
            withContext(NonCancellable) {
                try { notice = withContext(Dispatchers.IO) { action() } }
                catch (error: Exception) { notice = context.getString(R.string.documents_error,
                    error.message ?: error.javaClass.simpleName) }
                refresh(context)
            }
        } finally { busy = false; ModuleManager.endExternalOperation() }
    }

    private fun checked(command: String) {
        val result = WearVpnServiceCheck.capture(listOf("su", "-c", command), 15000)
        check(result.exitCode == 0) { result.output.ifBlank { "Root command failed" } }
    }
}
