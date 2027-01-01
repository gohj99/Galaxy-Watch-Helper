package com.gohj99.galaxywatchhelper.ui.main.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.transformedHeight
import com.gohj99.galaxywatchhelper.R
import com.gohj99.galaxywatchhelper.ui.Destinations
import com.gohj99.galaxywatchhelper.ui.LocalNavController
import com.gohj99.galaxywatchhelper.utils.AppEntryRule
import com.gohj99.galaxywatchhelper.utils.AppHookRule
import com.gohj99.galaxywatchhelper.utils.LocalMainScreenState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun AppHookListPage() {
    val navController = LocalNavController.current
    InstalledAppSelectionPage(
        title = stringResource(R.string.app_hooks_title),
        includeAllApps = true,
        onApplicationSelected = { navController?.navigate(Destinations.appHookDetail(it)) },
    )
}

@Composable
internal fun AppHookSettingsPage(packageName: String) {
    val context = LocalContext.current
    val state = LocalMainScreenState.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var label by remember(packageName) { mutableStateOf<String?>(null) }
    var entries by remember(packageName) { mutableStateOf(AppEntryRule()) }
    var canRestrict by remember(packageName) { mutableStateOf(false) }
    var blockSwipe by remember(packageName) { mutableStateOf(false) }
    var dpiText by remember(packageName) { mutableStateOf("") }
    var notice by remember(packageName) { mutableStateOf<String?>(null) }

    LaunchedEffect(packageName) {
        try {
            val (name, rule, allowed) = withContext(Dispatchers.IO) {
                val pm = context.packageManager
                val info = pm.getApplicationInfo(packageName, 0)
                val saved = AppEntryRule.read(context)["$packageName/${AppHookRule.userId}"]
                Triple(
                    info.loadLabel(pm).toString(),
                    AppHookRule.readUi(context, packageName).copy(entries = saved ?: AppEntryRule()),
                    AppEntryRule.canRestrict(packageName, AppEntryRule.homePackage(context)),
                )
            }
            label = name.ifBlank { packageName }
            entries = rule.entries
            canRestrict = allowed
            blockSwipe = rule.blockSwipe
            dpiText = rule.dpi?.toString().orEmpty()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            notice = context.getString(R.string.app_hook_load_failed, error.message.orEmpty())
        }
    }

    val dpi = dpiText.toIntOrNull()
    val valid = dpiText.isEmpty() || (dpi != null && dpi in AppHookRule.dpiRange)
    fun save(rule: AppHookRule) {
        focus.clearFocus()
        scope.launch {
            notice = context.getString(R.string.app_hook_saving)
            state.saveAppHook(context, packageName, rule).onSuccess {
                entries = rule.entries
                blockSwipe = rule.blockSwipe
                dpiText = rule.dpi?.toString().orEmpty()
                notice = context.getString(R.string.app_hook_saved)
            }.onFailure { error ->
                notice = context.getString(R.string.app_hook_failed, error.message ?: error.javaClass.simpleName)
            }
        }
    }

    SelectionPageScaffold(label ?: stringResource(R.string.app_hooks_title)) { spec ->
        item { SelectionMessage(packageName) }
        if (!AppHookRule.supports(packageName)) {
            item { SelectionMessage(stringResource(R.string.app_hook_framework)) }
            return@SelectionPageScaffold
        }
        if (label == null) {
            item { SelectionMessage(notice ?: stringResource(R.string.status_checking)) }
            return@SelectionPageScaffold
        }
        if (canRestrict) {
            item {
                SwitchButton(
                    checked = entries.blockLaunch,
                    onCheckedChange = {
                        entries = entries.copy(blockLaunch = it)
                        notice = null
                    },
                    enabled = !state.busy,
                    label = { Text(stringResource(R.string.app_hook_block_launch)) },
                    secondaryLabel = { Text(stringResource(R.string.app_hook_launch_hint)) },
                    transformation = SurfaceTransformation(spec),
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                )
            }
            item {
                SwitchButton(
                    checked = entries.blockServices,
                    onCheckedChange = {
                        entries = entries.copy(blockServices = it)
                        notice = null
                    },
                    enabled = !state.busy,
                    label = { Text(stringResource(R.string.app_hook_block_services)) },
                    secondaryLabel = { Text(stringResource(R.string.app_hook_services_hint)) },
                    transformation = SurfaceTransformation(spec),
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                )
            }
            item {
                SelectionMessage(
                    stringResource(
                        if (entries.blockBackground) R.string.app_hook_both_selected else R.string.app_hook_both_hint,
                    ),
                )
            }
        } else {
            item { SelectionMessage(stringResource(R.string.app_hook_entry_protected)) }
        }
        item {
            SwitchButton(
                checked = blockSwipe,
                onCheckedChange = {
                    blockSwipe = it
                    notice = null
                },
                enabled = !state.busy,
                label = { Text(stringResource(R.string.app_hook_block_swipe)) },
                secondaryLabel = { Text(stringResource(R.string.app_hook_keep_key)) },
                transformation = SurfaceTransformation(spec),
                modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
            )
        }
        item { Text(stringResource(R.string.app_hook_dpi), style = MaterialTheme.typography.titleMedium) }
        item {
            SelectionTextField(
                value = dpiText,
                onValueChange = {
                    if (it.all { digit -> digit in '0'..'9' }) {
                        dpiText = it
                        notice = null
                    }
                },
                enabled = !state.busy,
                placeholder = stringResource(R.string.app_hook_system_dpi),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            )
        }
        item {
            val range = AppHookRule.dpiRange
            SelectionMessage(
                stringResource(
                    if (valid) R.string.app_hook_dpi_hint else R.string.app_hook_dpi_error,
                    range.first, range.last,
                ),
            )
        }
        item {
            Button(
                onClick = { save(AppHookRule(blockSwipe, dpi, entries = entries)) },
                enabled = valid && !state.busy,
                transformation = SurfaceTransformation(spec),
                modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
            ) { Text(stringResource(R.string.app_hook_save)) }
        }
        item {
            FilledTonalButton(
                onClick = { save(AppHookRule()) },
                enabled = !state.busy,
                transformation = SurfaceTransformation(spec),
                modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
            ) { Text(stringResource(R.string.app_hook_reset)) }
        }
        item { SelectionMessage(notice ?: stringResource(R.string.app_hook_hint)) }
    }
}
