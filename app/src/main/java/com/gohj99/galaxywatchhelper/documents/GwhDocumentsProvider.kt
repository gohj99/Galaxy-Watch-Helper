package com.gohj99.galaxywatchhelper.documents

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.OperationCanceledException
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.system.ErrnoException
import android.system.OsConstants
import com.gohj99.galaxywatchhelper.R
import java.io.FileNotFoundException

/** Android enforces MANAGE_DOCUMENTS or the user's URI grant before entering this provider. */
class GwhDocumentsProvider : DocumentsProvider() {
    private val app: Context get() = requireNotNull(context)
    override fun onCreate() = true

    override fun queryRoots(projection: Array<out String>?): Cursor =
        MatrixCursor(projection ?: ROOT_COLUMNS).apply {
            if (GwhDocuments.enabled(app)) newRow().apply {
                put(Root.COLUMN_ROOT_ID, GwhDocuments.ROOT_ID)
                put(Root.COLUMN_DOCUMENT_ID, GwhDocuments.ROOT_DOCUMENT)
                put(Root.COLUMN_TITLE, app.getString(R.string.documents_storage))
                put(Root.COLUMN_SUMMARY, app.getString(R.string.app_name))
                put(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE or Root.FLAG_SUPPORTS_IS_CHILD or Root.FLAG_LOCAL_ONLY)
                put(Root.COLUMN_MIME_TYPES, "*/*")
                put(Root.COLUMN_ICON, R.mipmap.ic_launcher)
            }
        }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        documentCall { MatrixCursor(projection ?: DOCUMENT_COLUMNS).apply {
            addDocument(RootDocumentBackend.stat(app, documentId))
        } }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?,
        sortOrder: String?): Cursor = documentCall {
        MatrixCursor(projection ?: DOCUMENT_COLUMNS).apply {
            RootDocumentBackend.list(app, parentDocumentId)
                .sortedWith(compareBy<RootDocument> { !it.directory }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
                .forEach { addDocument(it) }
            setNotificationUri(app.contentResolver,
                DocumentsContract.buildChildDocumentsUri(GwhDocuments.AUTHORITY, parentDocumentId))
        }
    }

    override fun getDocumentType(documentId: String): String = documentCall {
        RootDocumentBackend.stat(app, documentId).mime
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean = documentCall {
        val parent = GwhDocuments.relative(parentDocumentId)
        val child = GwhDocuments.relative(documentId)
        child != parent && (parent.isEmpty() || child.startsWith("$parent/")) &&
            RootDocumentBackend.withSession(app) { it.stat(parentDocumentId).directory && it.stat(documentId).id == documentId }
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String =
        documentCall {
            val created = RootDocumentBackend.withSession(app) { it.create(parentDocumentId, mimeType, displayName) }
            notifyFolder(parentDocumentId)
            created.id
        }

    override fun renameDocument(documentId: String, displayName: String): String = documentCall {
        val renamed = RootDocumentBackend.withSession(app) { it.rename(documentId, displayName) }
        notifyFolder(GwhDocuments.parent(documentId))
        renamed.id
    }

    override fun deleteDocument(documentId: String) = documentCall {
        RootDocumentBackend.withSession(app) { it.delete(documentId) }
        revokeDocumentPermission(documentId)
        notifyFolder(GwhDocuments.parent(documentId))
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor =
        documentCall {
            GwhDocuments.requireEnabled(app)
            signal?.throwIfCanceled()
            val accessMode = ParcelFileDescriptor.parseMode(mode) and ParcelFileDescriptor.MODE_READ_WRITE
            val session = RootFileSession(app)
            var proxy: ParcelFileDescriptor? = null
            try {
                session.open(documentId, mode)
                signal?.setOnCancelListener { session.close() }
                val result = app.getSystemService(StorageManager::class.java).openProxyFileDescriptor(
                    accessMode, object : ProxyFileDescriptorCallback() {
                        private fun <T> io(block: () -> T): T = try {
                            GwhDocuments.requireEnabled(app)
                            signal?.throwIfCanceled()
                            block()
                        } catch (error: Exception) {
                            throw ErrnoException("GWH document I/O", OsConstants.EIO, error)
                        }
                        override fun onGetSize(): Long = io { session.size() }
                        override fun onRead(offset: Long, size: Int, data: ByteArray): Int =
                            io { session.read(offset, size, data) }
                        override fun onWrite(offset: Long, size: Int, data: ByteArray): Int =
                            io { session.write(offset, size, data) }
                        override fun onFsync() { io { session.sync() } }
                        override fun onRelease() {
                            signal?.setOnCancelListener(null)
                            runCatching { session.close() }
                        }
                    }, proxyHandler,
                )
                proxy = result
                signal?.throwIfCanceled()
                result
            } catch (error: Exception) {
                runCatching { proxy?.close() }
                runCatching { session.close() }
                throw error
            }
        }

    private fun MatrixCursor.addDocument(file: RootDocument) {
        var flags = 0
        if (file.writable) {
            flags = flags or if (file.directory) Document.FLAG_DIR_SUPPORTS_CREATE else Document.FLAG_SUPPORTS_WRITE
            if (file.id != GwhDocuments.ROOT_DOCUMENT) {
                flags = flags or Document.FLAG_SUPPORTS_RENAME or Document.FLAG_SUPPORTS_DELETE
            }
        }
        newRow().apply {
            put(Document.COLUMN_DOCUMENT_ID, file.id)
            put(Document.COLUMN_DISPLAY_NAME, if (file.relativePath.isEmpty()) app.getString(R.string.documents_storage) else file.name)
            put(Document.COLUMN_MIME_TYPE, file.mime)
            put(Document.COLUMN_FLAGS, flags)
            put(Document.COLUMN_SIZE, if (file.directory) null else file.size)
            put(Document.COLUMN_LAST_MODIFIED, file.modified)
        }
    }

    private fun MatrixCursor.RowBuilder.put(column: String, value: Any?) {
        // RowBuilder.add(name, value) leaves unrequested columns untouched.
        add(column, value)
    }

    private fun notifyFolder(id: String) {
        app.contentResolver.notifyChange(DocumentsContract.buildChildDocumentsUri(GwhDocuments.AUTHORITY, id), null)
        app.contentResolver.notifyChange(DocumentsContract.buildDocumentUri(GwhDocuments.AUTHORITY, id), null)
    }

    private inline fun <T> documentCall(block: () -> T): T = try { block() }
    catch (error: OperationCanceledException) { throw error }
    catch (error: FileNotFoundException) { throw error }
    catch (error: Exception) { throw FileNotFoundException(error.message ?: "Document operation failed").apply { initCause(error) } }

    companion object {
        private val ROOT_COLUMNS = arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY, Root.COLUMN_FLAGS, Root.COLUMN_MIME_TYPES, Root.COLUMN_ICON)
        private val DOCUMENT_COLUMNS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        private val proxyHandler by lazy {
            Handler(HandlerThread("GwhDocumentProxy").apply { start() }.looper)
        }
    }
}
