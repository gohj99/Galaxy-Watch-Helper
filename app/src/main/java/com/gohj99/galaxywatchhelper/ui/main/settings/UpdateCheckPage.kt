package com.gohj99.galaxywatchhelper.ui.main.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.gohj99.galaxywatchhelper.R
import com.gohj99.galaxywatchhelper.runtime.UpdateManager
import com.gohj99.galaxywatchhelper.runtime.UpdatePhase

@Composable
internal fun UpdateCheckPage() {
    val context = LocalContext.current
    val update = UpdateManager.state
    val listState = rememberTransformingLazyColumnState()
    val overscrollEffect = rememberOverscrollEffect()
    val transformationSpec = rememberTransformationSpec()
    val status = when (update.phase) {
        UpdatePhase.IDLE -> stringResource(R.string.update_status_idle)
        UpdatePhase.CHECKING -> stringResource(R.string.update_status_checking)
        UpdatePhase.RETRY_WAIT -> stringResource(R.string.update_status_retry_wait)
        UpdatePhase.UP_TO_DATE -> stringResource(R.string.update_status_current)
        UpdatePhase.AVAILABLE -> stringResource(R.string.update_status_available)
        UpdatePhase.DOWNLOADING -> stringResource(R.string.update_status_downloading)
        UpdatePhase.READY_TO_INSTALL -> stringResource(R.string.update_status_ready)
        UpdatePhase.AWAITING_INSTALL_PERMISSION -> stringResource(R.string.update_status_permission)
        UpdatePhase.INSTALLER_OPENED -> stringResource(R.string.update_status_installer_opened)
        UpdatePhase.INSTALLING -> stringResource(R.string.update_status_installing)
        UpdatePhase.INSTALLED -> stringResource(R.string.update_status_installed)
        UpdatePhase.ERROR -> stringResource(R.string.update_status_error)
    }
    val busy = update.phase == UpdatePhase.CHECKING ||
        update.phase == UpdatePhase.RETRY_WAIT || update.phase == UpdatePhase.DOWNLOADING ||
        update.phase == UpdatePhase.INSTALLING

    ScreenScaffold(scrollState = listState, overscrollEffect = overscrollEffect) { padding ->
        TransformingLazyColumn(
            state = listState,
            rotaryScrollableBehavior = RotaryScrollableDefaults.behavior(listState),
            overscrollEffect = overscrollEffect,
            contentPadding = padding,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item {
                ListHeader {
                    Text(
                        stringResource(R.string.update_title),
                        style = MaterialTheme.typography.titleLarge,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            item {
                Text(
                    status,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
            }
            update.release?.let { release ->
                item {
                    Text(
                        stringResource(R.string.update_version, release.version),
                        modifier = Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                    )
                }
                if (release.title != release.version) {
                    item {
                        Text(
                            release.title,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (release.notes.isNotBlank()) {
                    item {
                        Text(
                            release.notes.take(500),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if ((update.phase == UpdatePhase.ERROR || update.phase == UpdatePhase.RETRY_WAIT) &&
                !update.error.isNullOrBlank()
            ) {
                item {
                    Text(
                        update.error,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            if (update.phase == UpdatePhase.AWAITING_INSTALL_PERMISSION ||
                (update.phase == UpdatePhase.READY_TO_INSTALL && !context.packageManager.canRequestPackageInstalls())
            ) {
                item {
                    Text(
                        stringResource(R.string.update_permission_hint),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (update.phase == UpdatePhase.AVAILABLE || update.phase == UpdatePhase.READY_TO_INSTALL ||
                update.phase == UpdatePhase.INSTALLER_OPENED
            ) {
                item {
                    FilledTonalButton(
                        onClick = {
                            if (update.phase != UpdatePhase.AVAILABLE) {
                                UpdateManager.installDownloadedUpdate(context)
                            } else {
                                UpdateManager.downloadAndInstall(context)
                            }
                        },
                        enabled = !busy,
                        transformation = SurfaceTransformation(transformationSpec),
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                    ) {
                        Text(
                            stringResource(
                                if (update.phase == UpdatePhase.AVAILABLE) R.string.update_action_download_install
                                else R.string.update_action_install,
                            ),
                        )
                    }
                }
            }
            if (update.phase == UpdatePhase.INSTALLER_OPENED) {
                item {
                    Text(
                        stringResource(R.string.update_installer_hint),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            item {
                FilledTonalButton(
                    onClick = { UpdateManager.checkForUpdates(context) },
                    enabled = !busy,
                    transformation = SurfaceTransformation(transformationSpec),
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                ) { Text(stringResource(R.string.update_action_check)) }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}
