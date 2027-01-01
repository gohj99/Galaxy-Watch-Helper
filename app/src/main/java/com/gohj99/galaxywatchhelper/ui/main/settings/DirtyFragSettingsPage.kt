package com.gohj99.galaxywatchhelper.ui.main.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.wear.compose.material3.ListSubHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.RadioButton
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.gohj99.galaxywatchhelper.R
import com.gohj99.galaxywatchhelper.utils.DirtyFragManager
import kotlinx.coroutines.launch

@Composable
internal fun DirtyFragSettingsPage() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = DirtyFragManager.status
    val listState = rememberTransformingLazyColumnState()
    val overscrollEffect = rememberOverscrollEffect()
    val transformationSpec = rememberTransformationSpec()

    LaunchedEffect(Unit) { DirtyFragManager.refresh(context) }

    ScreenScaffold(scrollState = listState, overscrollEffect = overscrollEffect) { padding ->
        TransformingLazyColumn(
            modifier = Modifier.selectableGroup(),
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
                        stringResource(R.string.dirtyfrag_title),
                        style = MaterialTheme.typography.titleLarge,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            item {
                Text(
                    stringResource(R.string.dirtyfrag_summary),
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item {
                Text(
                    when {
                        state.checking -> stringResource(R.string.dirtyfrag_checking)
                        state.compatible -> stringResource(R.string.dirtyfrag_ready)
                        else -> stringResource(R.string.dirtyfrag_unavailable)
                    },
                    style = MaterialTheme.typography.titleSmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (!state.checking && state.managerCandidates.isNotEmpty()) {
                item {
                    ListSubHeader(
                        transformation = SurfaceTransformation(transformationSpec),
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                    ) { Text(stringResource(R.string.dirtyfrag_manager_selection)) }
                }
                state.managerCandidates.forEach { candidate ->
                    val selected = candidate.packageName == state.manager
                    item(key = "dirtyfrag-manager-${candidate.packageName}") {
                        RadioButton(
                            selected = selected,
                            onSelect = {
                                if (!selected) {
                                    scope.launch {
                                        DirtyFragManager.selectManager(context, candidate.packageName)
                                    }
                                }
                            },
                            enabled = !state.busy,
                            label = {
                                Text(
                                    stringResource(
                                        R.string.dirtyfrag_manager_candidate,
                                        candidate.label,
                                        candidate.version.ifBlank { stringResource(R.string.dirtyfrag_version_unknown) },
                                    ),
                                )
                            },
                            secondaryLabel = { Text(candidate.packageName, maxLines = Int.MAX_VALUE) },
                            transformation = SurfaceTransformation(transformationSpec),
                            modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                        )
                    }
                }
            }
            if (!state.checking && state.blockingReasons.isNotEmpty()) {
                item {
                    Text(
                        stringResource(R.string.dirtyfrag_diagnostics_title),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                state.blockingReasons.forEach { reason ->
                    item {
                        Text(
                            "• $reason",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
            item {
                FilledTonalButton(
                    onClick = { scope.launch { DirtyFragManager.run(context) } },
                    enabled = !state.busy && state.compatible,
                    transformation = SurfaceTransformation(transformationSpec),
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                ) { Text(stringResource(if (state.busy) R.string.dirtyfrag_running else R.string.dirtyfrag_run)) }
            }
            if (state.details.isNotEmpty()) {
                item {
                    Text(
                        state.details.joinToString("\n"),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            if (state.log.isNotBlank()) {
                item {
                    SelectionContainer {
                        Text(
                            state.log,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
            item {
                FilledTonalButton(
                    onClick = { scope.launch { DirtyFragManager.refresh(context) } },
                    enabled = !state.busy,
                    transformation = SurfaceTransformation(transformationSpec),
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                ) { Text(stringResource(R.string.action_refresh)) }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}
