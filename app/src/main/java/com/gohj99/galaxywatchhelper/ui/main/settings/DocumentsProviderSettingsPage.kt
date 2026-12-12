package com.gohj99.galaxywatchhelper.ui.main.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TitleCard
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.gohj99.galaxywatchhelper.R
import com.gohj99.galaxywatchhelper.utils.DocumentsProviderManager
import com.gohj99.galaxywatchhelper.utils.ModuleManager
import kotlinx.coroutines.launch

@Composable
internal fun DocumentsProviderSettingsPage() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val manager = DocumentsProviderManager
    val status = manager.status
    val available = !manager.busy && !ModuleManager.busy
    val listState = rememberTransformingLazyColumnState()
    val overscroll = rememberOverscrollEffect()
    val transform = rememberTransformationSpec()
    LaunchedEffect(Unit) { manager.refresh(context) }

    ScreenScaffold(scrollState = listState, overscrollEffect = overscroll) { padding ->
        TransformingLazyColumn(state = listState, contentPadding = padding,
            overscrollEffect = overscroll,
            rotaryScrollableBehavior = RotaryScrollableDefaults.behavior(listState),
            verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            item { ListHeader { Text(stringResource(R.string.documents_provider_title)) } }
            if (manager.busy) {
                item { androidx.compose.material3.LinearProgressIndicator(modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.primary, trackColor = MaterialTheme.colorScheme.primaryContainer) }
            }
            item {
                Text(stringResource(R.string.documents_provider_summary),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item {
                SwitchButton(checked = status.enabled,
                    onCheckedChange = { scope.launch { manager.setEnabled(context, it) } },
                    enabled = available && status.hasRoot,
                    label = { Text(stringResource(R.string.documents_enable)) },
                    secondaryLabel = { Text(stringResource(R.string.documents_enable_summary)) },
                    transformation = SurfaceTransformation(transform),
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transform))
            }
            item {
                Button(onClick = { manager.openFiles(context) },
                    enabled = available && status.enabled && status.hasRoot,
                    transformation = SurfaceTransformation(transform),
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transform)) {
                    Text(stringResource(R.string.documents_open_files))
                }
            }
            item {
                TitleCard(onClick = { scope.launch { manager.checkProvider(context) } },
                    enabled = available && status.enabled && status.hasRoot,
                    title = { Text(stringResource(R.string.documents_check)) },
                    subtitle = { Text(stringResource(if (status.hasRoot) R.string.documents_root_ready else R.string.documents_root_missing)) },
                    transformation = SurfaceTransformation(transform),
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transform))
            }
            item {
                Text(stringResource(if (status.systemHooked) R.string.documents_hook_ready else R.string.documents_hook_missing),
                    style = MaterialTheme.typography.bodySmall)
            }
            if (status.handledRequest) {
                item { Text(stringResource(R.string.documents_hook_observed), style = MaterialTheme.typography.bodySmall) }
            }
            item {
                TitleCard(onClick = { scope.launch { manager.revokeGrants(context) } }, enabled = available,
                    title = { Text(stringResource(R.string.documents_revoke)) },
                    subtitle = { Text(stringResource(R.string.documents_revoke_summary)) },
                    transformation = SurfaceTransformation(transform),
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transform))
            }
            item {
                FilledTonalButton(onClick = { scope.launch { manager.refresh(context) } }, enabled = available,
                    modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.documents_refresh)) }
            }
            if (manager.notice.isNotBlank()) {
                item { Text(manager.notice, style = MaterialTheme.typography.bodySmall) }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}
