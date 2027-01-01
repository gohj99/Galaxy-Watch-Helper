package com.gohj99.galaxywatchhelper.ui.documents

import android.os.SystemClock
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.gohj99.galaxywatchhelper.R
import com.gohj99.galaxywatchhelper.documents.GwhDocuments
import com.gohj99.galaxywatchhelper.documents.RootDocument
import com.gohj99.galaxywatchhelper.documents.RootFileSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

internal class DirectoryRows {
    val folders = mutableStateListOf<RootDocument>()
    val files = mutableStateListOf<RootDocument>()

    // Consume a single listing continuously. Only the frequency of UI updates is limited.
    suspend fun read(session: RootFileSession, id: String, include: (RootDocument) -> Boolean): Boolean {
        val job = currentCoroutineContext()
        val pendingFolders = ArrayList<RootDocument>()
        val pendingFiles = ArrayList<RootDocument>()
        var lastUpdate = SystemClock.uptimeMillis()
        fun publish() {
            Snapshot.withMutableSnapshot {
                folders.addAll(pendingFolders)
                files.addAll(pendingFiles)
            }
            pendingFolders.clear()
            pendingFiles.clear()
        }
        val directory = session.scan(id) { entry ->
            job.ensureActive()
            if (entry.directory) pendingFolders.add(entry)
            else if (include(entry)) pendingFiles.add(entry)
            val now = SystemClock.uptimeMillis()
            if (now - lastUpdate >= 50 || (folders.isEmpty() && files.isEmpty() &&
                    pendingFolders.size + pendingFiles.size >= 8)) {
                publish()
                lastUpdate = now
            }
        }
        publish()
        return directory
    }
}

internal class DirectoryState(val id: String, val revision: Int) {
    var rows by mutableStateOf(DirectoryRows())
    var loading by mutableStateOf(true)
    var error by mutableStateOf("")
    var systemStorage by mutableStateOf<String?>(null)
}

@Composable
internal fun rememberDirectory(
    id: String,
    refresh: Int,
    enabled: Boolean,
    browse: Boolean,
    include: (RootDocument) -> Boolean,
    onFileUri: (String) -> Unit,
): DirectoryState {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val loadFailed = stringResource(R.string.documents_operation_failed)
    val state = remember(id, refresh, enabled) { DirectoryState(id, refresh) }
    val current by rememberUpdatedState(state)
    LaunchedEffect(enabled, lifecycle) {
        if (!enabled) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // Keep only small, completed directories while this screen is in the foreground.
            val cache = object : LruCache<String, DirectoryRows>(4096) {
                override fun sizeOf(key: String, value: DirectoryRows) =
                    128 + value.folders.size + value.files.size
            }
            var session: RootFileSession? = null
            var revision = refresh
            try {
                snapshotFlow { current }.collectLatest { target ->
                    if (revision != target.revision) {
                        cache.evictAll()
                        revision = target.revision
                    }
                    val rows = DirectoryRows()
                    val cached = cache.remove(target.id)
                    target.rows = cached ?: rows
                    target.loading = true
                    target.error = ""
                    try {
                        val directory = withContext(Dispatchers.IO) {
                            GwhDocuments.requireEnabled(context)
                            val reader = session?.takeUnless { it.isClosed }
                                ?: RootFileSession(context, browse).also { session = it }
                            target.systemStorage = reader.systemStorage
                            rows.read(reader, target.id, include)
                        }
                        if (!directory) onFileUri(target.id)
                        else {
                            target.rows = rows
                            cache.put(target.id, rows)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        target.rows = rows
                        target.error = failure.message ?: loadFailed
                    } finally {
                        target.loading = false
                    }
                }
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { session?.close() }
            }
        }
    }
    return state
}
