package com.gohj99.galaxywatchhelper.documents

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import java.io.FileNotFoundException
import java.util.Locale

internal object GwhDocuments {
    const val PACKAGE = "com.gohj99.galaxywatchhelper"
    const val AUTHORITY = "$PACKAGE.documents"
    const val ACTIVITY = "$PACKAGE.ui.documents.DocumentsActivity"
    const val ALIAS = "$PACKAGE.DocumentsPicker"
    const val ENABLED = "gw_documents_provider_enabled"
    const val HOOK_MARKER = "gw_documents_provider_hook_marker"
    const val ROOT_ID = "primary"
    const val ROOT_DOCUMENT = "primary:"
    val actions = setOf(Intent.ACTION_OPEN_DOCUMENT, Intent.ACTION_CREATE_DOCUMENT,
        Intent.ACTION_GET_CONTENT, Intent.ACTION_OPEN_DOCUMENT_TREE)

    fun enabled(context: Context): Boolean = try {
        Settings.Global.getInt(context.contentResolver, ENABLED, 0) == 1
    } catch (_: RuntimeException) { false }

    fun requireEnabled(context: Context) {
        if (!enabled(context)) throw FileNotFoundException("GWH file provider is disabled")
    }

    fun relative(documentId: String): String {
        if (!documentId.startsWith(ROOT_DOCUMENT)) throw FileNotFoundException("Unknown document ID")
        val path = documentId.substring(ROOT_DOCUMENT.length)
        if (path.startsWith('/') || '\u0000' in path || path.split('/').any { it == "." || it == ".." }) {
            throw FileNotFoundException("Invalid document ID")
        }
        return path
    }

    fun parent(documentId: String): String {
        val path = relative(documentId)
        return ROOT_DOCUMENT + path.substringBeforeLast('/', "")
    }
}

internal data class RootDocument(
    val id: String,
    val name: String,
    val directory: Boolean,
    val size: Long,
    val modified: Long,
    val writable: Boolean,
) {
    val system: Boolean get() = id.startsWith('/')
    val mime: String get() = if (directory) Document.MIME_TYPE_DIR else
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "")
            .lowercase(Locale.ROOT)) ?: "application/octet-stream"
}

/** Absolute paths exist only in the standalone browser. SAF uses primary: IDs exclusively. */
internal object BrowserPaths {
    fun parent(id: String, storage: String?): String? = when {
        id == GwhDocuments.ROOT_DOCUMENT -> storage?.substringBeforeLast('/')
        !id.startsWith('/') -> GwhDocuments.parent(id)
        id == "/" -> null
        else -> id.substringBeforeLast('/').ifEmpty { "/" }
    }

    fun child(parent: String, name: String, storage: String): String {
        val id = when (parent) {
            GwhDocuments.ROOT_DOCUMENT, "/" -> parent + name
            else -> "$parent/$name"
        }
        return if (id == storage) GwhDocuments.ROOT_DOCUMENT else id
    }
}
