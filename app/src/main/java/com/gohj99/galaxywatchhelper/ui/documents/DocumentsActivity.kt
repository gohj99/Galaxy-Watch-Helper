package com.gohj99.galaxywatchhelper.ui.documents

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.MaterialTheme as PhoneMaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonGroup
import androidx.wear.compose.material3.Card
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.gohj99.galaxywatchhelper.R
import com.gohj99.galaxywatchhelper.documents.BrowserPaths
import com.gohj99.galaxywatchhelper.documents.GwhDocuments
import com.gohj99.galaxywatchhelper.documents.RootDocument
import com.gohj99.galaxywatchhelper.documents.RootDocumentBackend
import com.gohj99.galaxywatchhelper.ui.theme.GalaxyWatchHelperTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** Standalone Wear M3 browser, also used as the Activity-result target of SAF requests. */
class DocumentsActivity : ComponentActivity() {
    private var providerEnabled by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        if (intent.action != Intent.ACTION_MAIN && intent.action !in GwhDocuments.actions) { finish(); return }
        providerEnabled = GwhDocuments.enabled(this)
        setContent {
            GalaxyWatchHelperTheme {
                PhoneMaterialTheme(colorScheme = darkColorScheme(primary = MaterialTheme.colorScheme.primary,
                    background = Color.Black, surface = Color(0xFF14181D))) {
                    AppScaffold { FileScreen(providerEnabled) }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        providerEnabled = GwhDocuments.enabled(this)
    }

    private fun documentUri(id: String): Uri {
        GwhDocuments.relative(id)
        return DocumentsContract.buildDocumentUri(GwhDocuments.AUTHORITY, id)
    }

    private fun returnDocuments(ids: List<String>, mime: String, writable: Boolean = true) {
        if (!GwhDocuments.enabled(this) || ids.isEmpty() || ids.any { !it.startsWith(GwhDocuments.ROOT_DOCUMENT) }) { setResult(RESULT_CANCELED); finish(); return }
        val tree = intent.action == Intent.ACTION_OPEN_DOCUMENT_TREE
        val uris = ids.map { if (tree) DocumentsContract.buildTreeDocumentUri(GwhDocuments.AUTHORITY, it) else documentUri(it) }
        var flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
        if (intent.action != Intent.ACTION_GET_CONTENT) {
            flags = flags or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            if (writable) flags = flags or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        }
        if (tree) flags = flags or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
        val data = Intent().setDataAndType(uris.first(), mime).addFlags(flags)
        data.clipData = ClipData(getString(R.string.documents_files_title), arrayOf(mime), ClipData.Item(uris.first())).apply {
            uris.drop(1).forEach { addItem(ClipData.Item(it)) }
        }
        setResult(RESULT_OK, data)
        finish()
    }

    private fun viewFile(file: RootDocument, share: Boolean) {
        val uri = documentUri(file.id)
        val target = if (share) Intent(Intent.ACTION_SEND).setType(file.mime).putExtra(Intent.EXTRA_STREAM, uri)
            else Intent(Intent.ACTION_VIEW).setDataAndType(uri, file.mime)
        target.clipData = ClipData(file.name, arrayOf(file.mime), ClipData.Item(uri))
        target.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(target, getString(if (share) R.string.documents_share else R.string.documents_open)))
    }

    private fun createDocument(parent: String, mime: String, name: String): String {
        val created = DocumentsContract.createDocument(contentResolver, documentUri(parent), mime, name)
            ?: throw IOException(getString(R.string.documents_create_failed))
        return DocumentsContract.getDocumentId(created)
    }

    private fun initialFolder(): String = try {
        val uri = IntentCompat.getParcelableExtra(intent, DocumentsContract.EXTRA_INITIAL_URI, Uri::class.java)
        if (uri?.authority != GwhDocuments.AUTHORITY) GwhDocuments.ROOT_DOCUMENT else {
            val id = if (DocumentsContract.isTreeUri(uri)) DocumentsContract.getTreeDocumentId(uri)
                else DocumentsContract.getDocumentId(uri)
            GwhDocuments.relative(id)
            id
        }
    } catch (_: Exception) { GwhDocuments.ROOT_DOCUMENT }

    @Composable
    private fun FileScreen(enabled: Boolean) {
        val browse = intent.action == Intent.ACTION_MAIN
        val save = intent.action == Intent.ACTION_CREATE_DOCUMENT
        val tree = intent.action == Intent.ACTION_OPEN_DOCUMENT_TREE
        val multiple = !browse && !save && !tree && intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
        val scope = rememberCoroutineScope()
        var folder by rememberSaveable { mutableStateOf(if (browse) GwhDocuments.ROOT_DOCUMENT else initialFolder()) }
        var selection by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
        var name by rememberSaveable { mutableStateOf(intent.getStringExtra(Intent.EXTRA_TITLE)
            ?: getString(R.string.documents_default_name)) }
        var newFolder by rememberSaveable { mutableStateOf(false) }
        var newFolderName by rememberSaveable { mutableStateOf("") }
        var focused by remember { mutableStateOf<RootDocument?>(null) }
        var rename by remember { mutableStateOf(false) }
        var renameName by remember { mutableStateOf("") }
        var deleteConfirm by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        var operationError by remember(folder) { mutableStateOf("") }
        var refresh by remember { mutableIntStateOf(0) }
        val listState = rememberTransformingLazyColumnState()
        val overscroll = rememberOverscrollEffect()
        val transform = rememberTransformationSpec()
        val types = remember {
            intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.takeIf { it.isNotEmpty() }
                ?: arrayOf(intent.type ?: "*/*")
        }
        val directory = rememberDirectory(folder, refresh, enabled, browse,
            include = { browse || (!save && !tree && matchesMime(it.mime, types)) },
            onFileUri = { id -> folder = BrowserPaths.parent(id, null) ?: GwhDocuments.ROOT_DOCUMENT })
        val system = folder.startsWith('/')
        val parent = BrowserPaths.parent(folder, directory.systemStorage)
        val loading = directory.loading
        val error = operationError.ifEmpty { directory.error }
        val folders = directory.rows.folders.toList()
        val files = directory.rows.files.toList()
        val selectedIds = remember(selection) { selection.toHashSet() }
        var showSpinner by remember(directory) { mutableStateOf(false) }
        LaunchedEffect(directory, loading) {
            if (loading) delay(150)
            showSpinner = loading
        }
        LaunchedEffect(folder, focused != null, newFolder) { listState.scrollToItem(0) }

        fun operation(block: suspend () -> Unit) {
            if (busy) return
            scope.launch {
                busy = true; operationError = ""
                try { block() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { operationError = failure.message ?: getString(R.string.documents_operation_failed) }
                finally { busy = false }
            }
        }

        BackHandler(enabled = busy || newFolder || focused != null || folder != GwhDocuments.ROOT_DOCUMENT) {
            if (busy) return@BackHandler
            when {
                newFolder -> newFolder = false
                focused != null -> { focused = null; rename = false; deleteConfirm = false }
                else -> folder = parent ?: GwhDocuments.ROOT_DOCUMENT
            }
        }

        val title = when {
            browse -> R.string.documents_files_title
            save -> R.string.documents_save_title
            tree -> R.string.documents_choose_folder
            else -> R.string.documents_choose_file
        }
        ScreenScaffold(scrollState = listState, overscrollEffect = overscroll) { padding ->
            TransformingLazyColumn(state = listState, contentPadding = padding, overscrollEffect = overscroll,
                rotaryScrollableBehavior = RotaryScrollableDefaults.behavior(listState),
                verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (!enabled || focused != null || !browse) {
                    item {
                        ListHeader { Text(stringResource(title), style = MaterialTheme.typography.titleLarge,
                            textAlign = TextAlign.Center) }
                    }
                }
                if (!enabled) {
                    item { Text(stringResource(R.string.documents_disabled_notice), style = MaterialTheme.typography.bodySmall) }
                    item { FileButton(stringResource(R.string.documents_close)) { finish() } }
                } else if (focused != null) {
                    val file = focused!!
                    item {
                        DocumentHeading(file.name, if (file.directory) getString(R.string.documents_folder) else file.mime,
                            if (file.directory) R.drawable.ic_documents_folder else R.drawable.ic_documents_file)
                    }
                    item {
                        Text(if (file.directory) getString(R.string.documents_folder) else
                            Formatter.formatShortFileSize(this@DocumentsActivity, file.size),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (file.system) {
                        item { Text(file.id, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center) }
                        item { Text(stringResource(R.string.documents_read_only), color = MaterialTheme.colorScheme.primary) }
                    } else if (rename) {
                        item { NameField(renameName, { renameName = it }, stringResource(R.string.documents_name), !busy) }
                        item {
                            FileButton(stringResource(R.string.documents_rename), !busy && renameName.isNotBlank(), primary = true) {
                                operation {
                                    val updated = withContext(Dispatchers.IO) {
                                        val uri = DocumentsContract.renameDocument(contentResolver, documentUri(file.id), renameName)
                                            ?: throw IOException(getString(R.string.documents_operation_failed))
                                        RootDocumentBackend.stat(this@DocumentsActivity, DocumentsContract.getDocumentId(uri))
                                    }
                                    focused = updated; rename = false; refresh++
                                }
                            }
                        }
                    } else if (deleteConfirm) {
                        item { Text(stringResource(R.string.documents_delete_confirm, file.name),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                        item {
                            FileButton(stringResource(R.string.documents_delete), !busy, danger = true) {
                                operation {
                                    withContext(Dispatchers.IO) {
                                        check(DocumentsContract.deleteDocument(contentResolver, documentUri(file.id)))
                                    }
                                    focused = null; deleteConfirm = false; refresh++
                                }
                            }
                        }
                    } else {
                        if (file.directory) {
                            item { FileButton(stringResource(R.string.documents_open_folder), !busy, primary = true) {
                                folder = file.id; focused = null
                            } }
                        } else {
                            item { FileButton(stringResource(R.string.documents_open), !busy, primary = true) {
                                operation { viewFile(file, false) }
                            } }
                            item { FileButton(stringResource(R.string.documents_share), !busy) {
                                operation { viewFile(file, true) }
                            } }
                        }
                        item { FileButton(stringResource(R.string.documents_rename), !busy) {
                            renameName = file.name; rename = true
                        } }
                        item { FileButton(stringResource(R.string.documents_delete), !busy, danger = true) { deleteConfirm = true } }
                    }
                    item { FileButton(stringResource(R.string.documents_back_to_files), !busy) {
                        focused = null; rename = false; deleteConfirm = false
                    } }
                } else {
                    item { FolderHeading(folder, browse) }
                    if (!newFolder) {
                        if (browse && folder == GwhDocuments.ROOT_DOCUMENT) {
                            item {
                                Text(stringResource(R.string.documents_browse_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center)
                            }
                        }
                        item {
                            FolderActions(
                                canGoUp = parent != null,
                                system = system,
                                create = browse || save || tree,
                                busy = busy,
                                canCreate = directory.error.isEmpty() && (!loading || folders.isNotEmpty() || files.isNotEmpty()),
                                onUp = { parent?.let { folder = it } },
                                onAction = {
                                    when {
                                        system -> folder = GwhDocuments.ROOT_DOCUMENT
                                        browse || save || tree -> newFolder = true
                                        else -> { operationError = ""; refresh++ }
                                    }
                                },
                            )
                        }
                    }
                    if (save && !newFolder) {
                        item { NameField(name, { name = it }, stringResource(R.string.documents_name), !busy) }
                        item { FileButton(stringResource(R.string.documents_save), !busy && !loading && name.isNotBlank(), primary = true) {
                            operation {
                                val mime = intent.type?.takeUnless { '*' in it } ?: "application/octet-stream"
                                val id = withContext(Dispatchers.IO) { createDocument(folder, mime, name) }
                                returnDocuments(listOf(id), mime)
                            }
                        } }
                    }
                    if (tree && !newFolder) {
                        item { FileButton(stringResource(R.string.documents_use_folder), !busy && !loading && error.isEmpty(), primary = true) {
                            returnDocuments(listOf(folder), Document.MIME_TYPE_DIR)
                        } }
                    }
                    if (multiple && selection.isNotEmpty()) {
                        item { FileButton(stringResource(R.string.documents_select_count, selection.size), !busy, primary = true) {
                            returnDocuments(selection, intent.type ?: "*/*")
                        } }
                    }
                    if (newFolder) {
                        item { NameField(newFolderName, { newFolderName = it }, stringResource(R.string.documents_folder_name), !busy) }
                        item { FileButton(stringResource(R.string.documents_create_folder), !busy && newFolderName.isNotBlank(), primary = true) {
                            operation {
                                withContext(Dispatchers.IO) { createDocument(folder, Document.MIME_TYPE_DIR, newFolderName) }
                                newFolder = false; newFolderName = ""; refresh++
                            }
                        } }
                        item { FileButton(stringResource(R.string.documents_cancel), !busy) { newFolder = false } }
                    } else {
                        if (!loading && folders.isEmpty() && files.isEmpty() && error.isEmpty()) {
                            item { Text(stringResource(R.string.documents_empty), style = MaterialTheme.typography.bodySmall,
                                textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                        // Each section is already in name order. Only visible rows are composed.
                        for (section in listOf(folders, files)) {
                            items(section, key = { it.id }) { file ->
                                val checked = file.id in selectedIds
                                Card(onClick = {
                                    if (file.directory) folder = file.id
                                    else if (browse) focused = file
                                    else if (multiple) selection = if (checked) selection - file.id else selection + file.id
                                    else returnDocuments(listOf(file.id), file.mime, file.writable)
                                }, enabled = !busy,
                                    onLongClick = if (browse && !system) ({ focused = file }) else null,
                                    onLongClickLabel = if (browse && !system) getString(R.string.documents_manage) else null,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    transformation = SurfaceTransformation(transform),
                                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transform)
                                        .semantics { if (multiple && !file.directory) selected = checked }) {
                                    FileRow(file, checked)
                                }
                            }
                        }
                        if (loading && showSpinner) {
                            item(key = "loading") {
                                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                            }
                        }
                        if (browse || save || tree) {
                            item { FileButton(stringResource(R.string.documents_refresh), !busy && !loading) {
                                operationError = ""; refresh++
                            } }
                        }
                    }
                    if (!browse) { item { FileButton(stringResource(R.string.documents_cancel), !busy) { finish() } } }
                }
                if (error.isNotBlank()) {
                    item { Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                }
                item { Spacer(Modifier.height(20.dp)) }
            }
        }
    }

    private fun matchesMime(mime: String, types: Array<String>): Boolean {
        return types.any { it == "*/*" || it.equals(mime, true) ||
            (it.endsWith("/*") && mime.startsWith(it.substringBefore('/') + "/", true)) }
    }

    @Composable
    private fun FileRow(file: RootDocument, checked: Boolean) {
        Row(Modifier.fillMaxWidth().heightIn(min = 36.dp), horizontalArrangement = Arrangement.spacedBy(9.dp),
            verticalAlignment = Alignment.CenterVertically) {
            val icon = when {
                checked -> R.drawable.ic_documents_check
                file.directory -> R.drawable.ic_documents_folder
                else -> R.drawable.ic_documents_file
            }
            DocumentIcon(icon)
            Column(Modifier.weight(1f)) {
                Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                if (!file.directory) {
                    val size = remember(file.size) { Formatter.formatShortFileSize(this@DocumentsActivity, file.size) }
                    Text(if (checked) stringResource(R.string.documents_selected) else size,
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun FolderHeading(id: String, browse: Boolean) {
    val system = id.startsWith('/')
    val path = if (system) id else GwhDocuments.relative(id)
    val title = when (path) {
        "" -> stringResource(R.string.documents_storage)
        "/" -> stringResource(R.string.documents_root)
        else -> path.substringAfterLast('/')
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (browse) {
            ListHeader {
                Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        } else {
            Text(title, style = MaterialTheme.typography.labelMedium, maxLines = 2,
                textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
        }
        val subtitle = when {
            system -> "$path · ${stringResource(R.string.documents_read_only)}"
            '/' in path -> path
            else -> null
        }
        if (subtitle != null) {
            Text(subtitle, maxLines = 1, overflow = TextOverflow.StartEllipsis,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun FolderActions(
    canGoUp: Boolean, system: Boolean, create: Boolean, busy: Boolean, canCreate: Boolean,
    onUp: () -> Unit, onAction: () -> Unit,
) {
    val (icon, description) = when {
        system -> R.drawable.ic_documents_home to R.string.documents_storage
        create -> R.drawable.ic_documents_create_new_folder to R.string.documents_new_folder
        else -> R.drawable.ic_documents_refresh to R.string.documents_refresh
    }
    val enabled = !busy && (system || !create || canCreate)
    if (!canGoUp) {
        FilledIconButton(onClick = onAction, enabled = enabled) {
            Icon(painterResource(icon), stringResource(description))
        }
        return
    }
    val up = remember { MutableInteractionSource() }
    val action = remember { MutableInteractionSource() }
    ButtonGroup(Modifier.fillMaxWidth(0.78f), contentPadding = PaddingValues(0.dp)) {
        FilledTonalIconButton(onClick = onUp, enabled = !busy, interactionSource = up,
            modifier = Modifier.animateWidth(up)) {
            Icon(painterResource(R.drawable.ic_documents_arrow_upward), stringResource(R.string.documents_up))
        }
        FilledIconButton(onClick = onAction, enabled = enabled, interactionSource = action,
            modifier = Modifier.animateWidth(action)) {
            Icon(painterResource(icon), stringResource(description))
        }
    }
}

@Composable
private fun DocumentIcon(resource: Int) {
    val colors = MaterialTheme.colorScheme
    val (background, tint) = when (resource) {
        R.drawable.ic_documents_check -> colors.primary to colors.onPrimary
        R.drawable.ic_documents_folder -> colors.primaryContainer to colors.onPrimaryContainer
        else -> colors.surfaceContainerHigh to colors.onSurfaceVariant
    }
    Box(Modifier.size(32.dp).background(background, CircleShape), contentAlignment = Alignment.Center) {
        Icon(painterResource(resource), contentDescription = null, modifier = Modifier.size(19.dp), tint = tint)
    }
}

@Composable
private fun DocumentHeading(title: String, subtitle: String, icon: Int) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        DocumentIcon(icon)
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2,
            overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 2,
            overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
private fun FileButton(label: String, enabled: Boolean = true, primary: Boolean = false,
    danger: Boolean = false, onClick: () -> Unit) {
    if (primary) {
        Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
            Text(label, maxLines = 2, textAlign = TextAlign.Center)
        }
    } else FilledTonalButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Text(label, maxLines = 2, textAlign = TextAlign.Center,
            color = if (danger) MaterialTheme.colorScheme.error else Color.Unspecified)
    }
}

@Composable
private fun NameField(value: String, onChange: (String) -> Unit, label: String, enabled: Boolean = true) {
    OutlinedTextField(value = value, onValueChange = onChange, label = { androidx.compose.material3.Text(label) },
        enabled = enabled, singleLine = true, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth())
}
