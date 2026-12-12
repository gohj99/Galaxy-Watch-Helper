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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TitleCard
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.gohj99.galaxywatchhelper.R
import com.gohj99.galaxywatchhelper.documents.GwhDocuments
import com.gohj99.galaxywatchhelper.documents.RootDocument
import com.gohj99.galaxywatchhelper.documents.RootDocumentBackend
import com.gohj99.galaxywatchhelper.ui.theme.GalaxyWatchHelperTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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

    private fun documentUri(id: String) = DocumentsContract.buildDocumentUri(GwhDocuments.AUTHORITY, id)

    private fun returnDocuments(ids: List<String>, mime: String, writable: Boolean = true) {
        if (!GwhDocuments.enabled(this) || ids.isEmpty()) { setResult(RESULT_CANCELED); finish(); return }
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
        var folder by rememberSaveable { mutableStateOf(initialFolder()) }
        var selection by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
        var name by rememberSaveable { mutableStateOf(intent.getStringExtra(Intent.EXTRA_TITLE)
            ?: getString(R.string.documents_default_name)) }
        var newFolder by rememberSaveable { mutableStateOf(false) }
        var newFolderName by rememberSaveable { mutableStateOf("") }
        var files by remember { mutableStateOf<List<RootDocument>>(emptyList()) }
        var focused by remember { mutableStateOf<RootDocument?>(null) }
        var rename by remember { mutableStateOf(false) }
        var renameName by remember { mutableStateOf("") }
        var deleteConfirm by remember { mutableStateOf(false) }
        var loading by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf("") }
        var refresh by remember { mutableIntStateOf(0) }
        val listState = rememberTransformingLazyColumnState()
        val overscroll = rememberOverscrollEffect()
        val transform = rememberTransformationSpec()

        fun operation(block: suspend () -> Unit) {
            if (busy) return
            scope.launch {
                busy = true; error = ""
                try { block() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { error = failure.message ?: getString(R.string.documents_operation_failed) }
                finally { busy = false }
            }
        }

        BackHandler(enabled = busy || newFolder || focused != null || folder != GwhDocuments.ROOT_DOCUMENT) {
            if (busy) return@BackHandler
            when {
                newFolder -> newFolder = false
                focused != null -> { focused = null; rename = false; deleteConfirm = false }
                else -> folder = GwhDocuments.parent(folder)
            }
        }

        LaunchedEffect(folder, refresh, enabled) {
            files = emptyList(); error = ""
            if (!enabled) return@LaunchedEffect
            loading = true
            try {
                val location = withContext(Dispatchers.IO) { RootDocumentBackend.stat(this@DocumentsActivity, folder) }
                if (!location.directory) { folder = GwhDocuments.parent(folder); return@LaunchedEffect }
                files = withContext(Dispatchers.IO) { RootDocumentBackend.list(this@DocumentsActivity, folder) }
                    .sortedWith(compareBy<RootDocument> { !it.directory }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
                listState.scrollToItem(0)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = failure.message ?: getString(R.string.documents_operation_failed) }
            finally { loading = false }
        }

        val visible = files.filter { it.directory || ((!save && !tree) && (browse || matchesMime(it.mime))) }
        val title = when {
            browse -> R.string.documents_files_title
            save -> R.string.documents_save_title
            tree -> R.string.documents_choose_folder
            else -> R.string.documents_choose_file
        }
        ScreenScaffold(scrollState = listState, overscrollEffect = overscroll) { padding ->
            TransformingLazyColumn(state = listState, contentPadding = padding, overscrollEffect = overscroll,
                rotaryScrollableBehavior = RotaryScrollableDefaults.behavior(listState),
                verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                item {
                    ListHeader { Text(stringResource(title), style = MaterialTheme.typography.titleLarge,
                        textAlign = TextAlign.Center) }
                }
                if (enabled && (loading || busy)) {
                    item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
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
                    if (rename) {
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
                    item {
                        val path = GwhDocuments.relative(folder)
                        DocumentHeading(if (path.isEmpty()) getString(R.string.documents_storage) else path.substringAfterLast('/'),
                            if (path.isEmpty()) getString(if (browse) R.string.documents_browse_hint else R.string.documents_storage_hint) else path,
                            R.drawable.ic_documents_folder)
                    }
                    if (folder != GwhDocuments.ROOT_DOCUMENT) {
                        item { FileButton(stringResource(R.string.documents_up), !busy) { folder = GwhDocuments.parent(folder) } }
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
                        if (!loading && (browse || save || tree)) {
                            item { FileButton(stringResource(R.string.documents_new_folder), !busy && error.isEmpty()) { newFolder = true } }
                        }
                        if (!loading && visible.isEmpty() && error.isEmpty()) {
                            item { Text(stringResource(R.string.documents_empty), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                        visible.forEach { file ->
                            item(key = file.id) {
                                val checked = file.id in selection
                                TitleCard(onClick = {
                                    if (file.directory) folder = file.id
                                    else if (browse) focused = file
                                    else if (multiple) selection = if (checked) selection - file.id else selection + file.id
                                    else returnDocuments(listOf(file.id), file.mime, file.writable)
                                }, enabled = !busy && !loading,
                                    onLongClick = if (browse) ({ focused = file }) else null,
                                    onLongClickLabel = if (browse) getString(R.string.documents_manage) else null,
                                    title = {
                                        FileRow(file, checked)
                                    }, transformation = SurfaceTransformation(transform),
                                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transform)
                                        .semantics { if (multiple && !file.directory) selected = checked })
                            }
                        }
                        item { FileButton(stringResource(R.string.documents_refresh), !busy && !loading) { refresh++ } }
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

    private fun matchesMime(mime: String): Boolean {
        val types = intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.takeIf { it.isNotEmpty() }
            ?: arrayOf(intent.type ?: "*/*")
        return types.any { it == "*/*" || it.equals(mime, true) ||
            (it.endsWith("/*") && mime.startsWith(it.substringBefore('/') + "/", true)) }
    }

    @Composable
    private fun FileRow(file: RootDocument, checked: Boolean) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            DocumentIcon(if (file.directory) R.drawable.ic_documents_folder else R.drawable.ic_documents_file)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                Text(when {
                    checked -> getString(R.string.documents_selected)
                    file.directory -> getString(R.string.documents_folder)
                    else -> Formatter.formatShortFileSize(this@DocumentsActivity, file.size)
                }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun DocumentIcon(resource: Int) {
    Box(Modifier.size(36.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
        contentAlignment = Alignment.Center) {
        Icon(painterResource(resource), contentDescription = null, modifier = Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onPrimaryContainer)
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
