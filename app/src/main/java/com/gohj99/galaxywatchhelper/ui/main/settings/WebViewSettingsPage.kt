package com.gohj99.galaxywatchhelper.ui.main.settings

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.LinearProgressIndicator
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TitleCard
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.gohj99.galaxywatchhelper.R
import com.gohj99.galaxywatchhelper.utils.LocalMainScreenState
import com.gohj99.galaxywatchhelper.utils.WebViewManager
import com.gohj99.galaxywatchhelper.utils.WebViewInstallProgress
import com.gohj99.galaxywatchhelper.utils.WebViewInstallStage
import kotlinx.coroutines.launch

@Composable
internal fun WebViewSettingsPage() {
    val manager = WebViewManager
    val modules = LocalMainScreenState.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberTransformingLazyColumnState()
    val overscroll = rememberOverscrollEffect()
    val transformation = rememberTransformationSpec()
    LaunchedEffect(Unit) { manager.refresh(); modules.refreshStatus(context) }
    val status = manager.status
    val available = status.hasRoot && !manager.busy && !modules.busy
    ScreenScaffold(scrollState = listState, overscrollEffect = overscroll) { padding ->
        TransformingLazyColumn(
            state = listState,
            rotaryScrollableBehavior = RotaryScrollableDefaults.behavior(listState),
            overscrollEffect = overscroll,
            contentPadding = padding,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item { ListHeader { Text(stringResource(R.string.webview_title)) } }
            item {
                Text(stringResource(R.string.webview_summary), style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            }
            item(key = "webview_installer") {
                val progress = manager.installProgress
                if (progress != null) {
                    WebViewInstallProgressContent(progress,
                        Modifier.fillMaxWidth().transformedHeight(this, transformation))
                } else {
                    TitleCard(
                        onClick = { scope.launch { manager.install(context) } }, enabled = available,
                        title = { Text(stringResource(R.string.webview_download_install)) },
                        subtitle = { Text(stringResource(R.string.webview_download_summary)) },
                        transformation = SurfaceTransformation(transformation),
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, transformation),
                    )
                }
            }
            if (manager.notice.isNotBlank()) item { Text(manager.notice, style = MaterialTheme.typography.bodySmall) }
            if (status.installed && status.protocolSupported) {
                status.version?.let { version ->
                    item { Text("WearOS-Webview v$version", style = MaterialTheme.typography.bodySmall) }
                }
                item {
                    SwitchButton(
                        checked = status.enhanced,
                        onCheckedChange = { enabled -> scope.launch { manager.setEnhanced(context, enabled) } },
                        enabled = available && status.canEnable,
                        label = { Text(stringResource(R.string.webview_enhanced)) },
                        secondaryLabel = {
                            Text(stringResource(when {
                                status.disabled -> R.string.webview_disabled
                                !status.hasModuleApk -> R.string.webview_apk_missing
                                status.enhanced -> R.string.webview_data_ready
                                else -> R.string.webview_enhanced_summary
                            }))
                        },
                        transformation = SurfaceTransformation(transformation),
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, transformation),
                    )
                }
                if (!status.disabled && (status.legacyAutoInstall || status.requestedMode == "enhanced" && !status.enhanced)) {
                    item {
                        TitleCard(
                            onClick = { scope.launch { manager.setEnhanced(context, false) } }, enabled = available,
                            title = { Text(stringResource(R.string.webview_stop_auto_install)) },
                            subtitle = { Text(stringResource(if (status.legacyAutoInstall)
                                R.string.webview_legacy_install else R.string.webview_data_pending)) },
                            transformation = SurfaceTransformation(transformation),
                            modifier = Modifier.fillMaxWidth().transformedHeight(this, transformation),
                        )
                    }
                }
                if (!status.disabled && (status.pending || status.bootMode != status.requestedMode)) {
                    item { Text(stringResource(R.string.webview_reboot_pending), style = MaterialTheme.typography.bodySmall) }
                }
                if (!status.pending && !status.disabled) {
                    item {
                        TitleCard(
                            onClick = { scope.launch { manager.diagnostics(context) } }, enabled = available,
                            title = { Text(stringResource(R.string.webview_diagnostics)) },
                            transformation = SurfaceTransformation(transformation),
                            modifier = Modifier.fillMaxWidth().transformedHeight(this, transformation),
                        )
                    }
                }
            } else if (status.installed) {
                item { Text(stringResource(R.string.webview_upgrade_required)) }
            }
            item {
                TitleCard(
                    onClick = { scope.launch { manager.refresh(); modules.refreshStatus(context) } },
                    enabled = !manager.busy && !modules.busy,
                    title = { Text(stringResource(R.string.webview_refresh)) },
                    transformation = SurfaceTransformation(transformation),
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transformation),
                )
            }
            item {
                TitleCard(
                    onClick = { scope.launch { modules.rebootDevice(context) } }, enabled = available,
                    title = { Text(stringResource(R.string.webview_reboot)) },
                    transformation = SurfaceTransformation(transformation),
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transformation),
                )
            }
            item {
                Text(stringResource(when {
                    !status.installed -> R.string.webview_module_missing
                    status.disabled -> R.string.webview_disabled
                    status.pending || status.bootMode == "pending" -> R.string.webview_boot_pending
                    status.bootMode == "enhanced" -> R.string.webview_boot_enhanced
                    else -> R.string.webview_boot_basic
                }), style = MaterialTheme.typography.bodySmall)
            }
            if (modules.notice.isNotBlank()) item { Text(modules.notice, style = MaterialTheme.typography.bodySmall) }
            if (!status.hasRoot) item { Text(stringResource(R.string.status_root_required)) }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun WebViewInstallProgressContent(progress: WebViewInstallProgress, modifier: Modifier) {
    val context = LocalContext.current
    val label = stringResource(when (progress.stage) {
        WebViewInstallStage.CHECKING -> R.string.webview_progress_checking
        WebViewInstallStage.CONNECTING -> R.string.webview_progress_connecting
        WebViewInstallStage.DOWNLOADING -> R.string.webview_progress_downloading
        WebViewInstallStage.VERIFYING -> R.string.webview_progress_verifying
        WebViewInstallStage.COPYING -> R.string.webview_progress_copying
        WebViewInstallStage.INSTALLING -> R.string.webview_progress_installing
        WebViewInstallStage.CONFIGURING -> R.string.webview_progress_configuring
    })
    val fraction = progress.fraction
    Column(
        modifier = modifier.padding(horizontal = 10.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            progress.version?.let { "$label v$it" } ?: label,
            style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center,
        )
        if (progress.stage == WebViewInstallStage.DOWNLOADING && fraction != null) {
            // Wear Material 3 collects the initial callback in snapshotFlow. Read state inside it.
            val currentFraction = rememberUpdatedState(fraction)
            LinearProgressIndicator(
                progress = { currentFraction.value },
                modifier = Modifier.fillMaxWidth().progressSemantics(fraction),
            )
            // Download completion is separate from verification and installation.
            val percent = progress.totalBytes?.let {
                (progress.downloadedBytes * 100 / it).coerceIn(0L, 100L).toInt()
            } ?: 0
            Text(stringResource(R.string.webview_progress_percent, percent))
        } else {
            CircularProgressIndicator(modifier = Modifier.size(24.dp))
        }
        if (progress.stage == WebViewInstallStage.DOWNLOADING) {
            val downloaded = Formatter.formatShortFileSize(context, progress.downloadedBytes)
            val total = progress.totalBytes
            Text(
                if (total != null) stringResource(R.string.webview_progress_bytes, downloaded,
                    Formatter.formatShortFileSize(context, total))
                else stringResource(R.string.webview_progress_bytes_unknown, downloaded),
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
            )
        }
    }
}
