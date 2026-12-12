package com.gohj99.galaxywatchhelper.documents

import android.content.Context
import android.os.Process
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Each private worker is rooted; the caller and provider retain the ordinary application UID. */
internal class RootFileSession(context: Context) : Closeable {
    private val closed = AtomicBoolean(false)
    private val process = ProcessBuilder("su", "-c",
        "CLASSPATH=${quote(context.applicationInfo.sourceDir)} exec /system/bin/app_process /system/bin " +
            "${RootFileWorker::class.java.name} ${quote("/storage/emulated/${Process.myUid() / 100000}")}")
        .start()
    private val input = DataInputStream(BufferedInputStream(process.inputStream))
    private val output = DataOutputStream(BufferedOutputStream(process.outputStream))

    init {
        // Keep ART/su diagnostics out of the binary protocol, without ever filling the error pipe.
        thread(name = "GwhFileRootErrors", isDaemon = true) {
            runCatching { process.errorStream.use { stream ->
                val buffer = ByteArray(4096)
                while (stream.read(buffer) >= 0) { /* drain */ }
            } }
        }
        try {
            guarded {
                check(input.readInt() == RootFileWorker.MAGIC && input.readInt() == RootFileWorker.VERSION) {
                    "Unexpected root file service"
                }
                if (!input.readBoolean()) throw IOException(input.readUTF())
                input.readUTF() // Worker confirms its canonical, validated storage root.
            }
        } catch (error: Exception) {
            abort(); throw IOException("Cannot start root file service: ${error.message ?: error.javaClass.simpleName}", error)
        }
    }

    fun list(id: String): List<RootDocument> = request(RootFileWorker.LIST,
        { it.writeUTF(GwhDocuments.relative(id)) }) { stream ->
        val count = stream.readInt()
        if (count !in 0..100000) throw IOException("Invalid document count")
        List(count) { entry(stream) }
    }

    fun stat(id: String): RootDocument = request(RootFileWorker.STAT,
        { it.writeUTF(GwhDocuments.relative(id)) }, ::entry)

    fun create(parent: String, mime: String, displayName: String): RootDocument {
        val extension = if (mime == Document.MIME_TYPE_DIR) null else
            MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
        val existingMime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(
            displayName.substringAfterLast('.', "").lowercase(Locale.ROOT))
        val name = if (extension != null && !mime.equals(existingMime, ignoreCase = true))
            "$displayName.$extension" else displayName
        return request(RootFileWorker.CREATE, {
            it.writeUTF(GwhDocuments.relative(parent)); it.writeUTF(name)
            it.writeBoolean(mime == Document.MIME_TYPE_DIR)
        }, ::entry)
    }

    fun rename(id: String, name: String): RootDocument = request(RootFileWorker.RENAME, {
        it.writeUTF(GwhDocuments.relative(id)); it.writeUTF(name)
    }, ::entry)

    fun delete(id: String) = request(RootFileWorker.DELETE,
        { it.writeUTF(GwhDocuments.relative(id)) }) { Unit }

    fun open(id: String, mode: String) = request(RootFileWorker.OPEN, {
        it.writeUTF(GwhDocuments.relative(id)); it.writeUTF(mode)
    }) { Unit }

    fun size(): Long = request(RootFileWorker.SIZE, {}) { it.readLong() }

    fun read(offset: Long, size: Int, data: ByteArray): Int = request(RootFileWorker.READ, {
        it.writeLong(offset); it.writeInt(size)
    }) {
        val count = it.readInt()
        if (count !in 0..minOf(size, data.size)) throw IOException("Invalid read size")
        it.readFully(data, 0, count); count
    }

    fun write(offset: Long, size: Int, data: ByteArray): Int = request(RootFileWorker.WRITE, {
        it.writeLong(offset); it.writeInt(size); it.write(data, 0, size)
    }) { it.readInt().also { count -> if (count != size) throw IOException("Incomplete write") } }

    fun sync() = request(RootFileWorker.SYNC, {}) { Unit }

    @Synchronized private fun <T> request(op: Int, write: (DataOutputStream) -> Unit,
        read: (DataInputStream) -> T): T = guarded {
        if (closed.get()) throw IOException("Root file service is closed")
        output.writeInt(op); write(output); output.flush()
        if (!input.readBoolean()) throw IOException(input.readUTF())
        read(input)
    }

    private fun <T> guarded(block: () -> T): T {
        val timeout = watchdog.schedule({ abort() }, 30, TimeUnit.SECONDS)
        return try { block() } catch (error: Exception) {
            abort(); throw error
        } finally { timeout.cancel(false) }
    }

    private fun abort() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { process.destroyForcibly() }
        // Process pipe close can block behind read(): never close it on the single watchdog thread.
        thread(name = "GwhFileRootClose", isDaemon = true) {
            runCatching { output.close() }; runCatching { input.close() }
        }
    }

    @Synchronized override fun close() {
        if (closed.get()) return
        try {
            runCatching { output.writeInt(RootFileWorker.CLOSE); output.flush() }
            if (!process.waitFor(150, TimeUnit.MILLISECONDS)) process.destroyForcibly()
        } finally { abort() }
    }

    companion object {
        private val watchdog = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "GwhFileRootTimeout").apply { isDaemon = true }
        }
        private fun quote(value: String) = "'${value.replace("'", "'\\''")}'"
        private fun entry(input: DataInputStream) = RootDocument(input.readUTF(), input.readUTF(),
            input.readBoolean(), input.readLong(), input.readLong(), input.readBoolean())
    }
}

internal object RootDocumentBackend {
    fun <T> withSession(context: Context, block: (RootFileSession) -> T): T {
        GwhDocuments.requireEnabled(context)
        return RootFileSession(context).use(block)
    }
    fun list(context: Context, id: String) = withSession(context) { it.list(id) }
    fun stat(context: Context, id: String) = withSession(context) { it.stat(id) }
}
