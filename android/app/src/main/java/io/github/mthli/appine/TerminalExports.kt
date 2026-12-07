package io.github.mthli.appine

import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CancellationException
import kotlin.concurrent.read
import kotlin.concurrent.thread

/** Owns one guest-file export request and its copy across activity recreation, but never process death. */
internal class TerminalExports(application: Application) : AndroidViewModel(application) {
    data class Source(val path: String, val name: String, val mime: String)

    data class Result(val saved: List<String>, val failures: List<String>)

    private val notifications = MutableLiveData(Unit)
    val changes: LiveData<Unit> get() = notifications

    /** A guest file picker is open. */
    var selecting: Boolean = false
        private set

    /** The file chosen from [GuestFilePickerDialog], waiting for the Save As result. */
    var pending: Source? = null
        private set

    /** The Save As activity has already been launched for [pending]. */
    var destinationRequested: Boolean = false
        private set

    /** A source-to-destination copy is running. */
    var exporting: Boolean = false
        private set

    /** The latest completed download, retained until its dialog is dismissed. */
    var result: Result? = null
        private set

    private var batch: ExportBatch? = null
    private val main = Handler(Looper.getMainLooper())

    val occupied: Boolean get() = selecting || pending != null || exporting || result != null

    fun begin(): Boolean {
        if (occupied) return false
        selecting = true
        changed()
        return true
    }

    fun cancelSelection() {
        if (!selecting) return
        selecting = false
        changed()
    }

    fun selected(source: Source) {
        if (!selecting) return
        selecting = false
        pending = source
        destinationRequested = false
        changed()
    }

    fun markDestinationRequested() {
        if (pending == null || destinationRequested) return
        destinationRequested = true
        changed()
    }

    /** The Save As activity was cancelled, or no activity can handle it. */
    fun cancelDestination() {
        if (pending == null && !destinationRequested) return
        pending = null
        destinationRequested = false
        changed()
    }

    /** Starts copying [destination]'s pending guest file; false when there is nothing to copy. */
    fun start(destination: Uri): Boolean {
        val source = pending ?: return false
        if (exporting) return false
        pending = null
        destinationRequested = false
        val active = ExportBatch()
        batch = active
        exporting = true
        changed()
        thread(name = "terminal-export") {
            val result = export(source, destination, active)
            main.post {
                batch = null
                exporting = false
                this@TerminalExports.result = result
                changed()
            }
        }
        return true
    }

    fun cancelExport() {
        batch?.cancel()
    }

    fun dismissResult() {
        result = null
        changed()
    }

    override fun onCleared() {
        cancelExport()
    }

    private fun export(source: Source, destination: Uri, active: ExportBatch): Result {
        val context = getApplication<Application>()
        val resolver = context.contentResolver
        val temp = try {
            File.createTempFile("terminal-export-", null, context.cacheDir)
        } catch (e: Exception) {
            return Result(
                emptyList(),
                listOf(context.getString(R.string.download_file_failed, source.name, e.message ?: e.javaClass.simpleName)),
            )
        }
        var targetStarted = false
        return try {
            FileOutputStream(temp).use { output ->
                copyStoreFileTo(Rootfs.store(context).path, source.path, output, active::check)
            }
            active.check()
            val output = resolver.openOutputStream(destination, "wt")
                ?: throw IOException("Document provider returned no output stream")
            targetStarted = true
            output.use { out ->
                FileInputStream(temp).use { input ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        active.check()
                        val count = input.read(buffer)
                        if (count < 0) break
                        out.write(buffer, 0, count)
                    }
                }
                out.flush()
            }
            Result(listOf(destinationName(resolver, destination) ?: source.name), emptyList())
        } catch (_: CancellationException) {
            if (targetStarted) deleteDestination(resolver, destination)
            Result(emptyList(), listOf(context.getString(R.string.download_files_cancelled)))
        } catch (e: Exception) {
            if (targetStarted) deleteDestination(resolver, destination)
            Result(
                emptyList(),
                listOf(context.getString(R.string.download_file_failed, source.name, e.message ?: e.javaClass.simpleName)),
            )
        } finally {
            temp.delete()
        }
    }

    private fun destinationName(resolver: ContentResolver, uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()

    /** Best effort: a provider may not support deleting the document it just created. */
    private fun deleteDestination(resolver: ContentResolver, uri: Uri) {
        runCatching { DocumentsContract.deleteDocument(resolver, uri) }
    }

    private fun changed() {
        notifications.value = Unit
    }

    companion object {
        /**
         * Streams regular guest file [path] into [output]. The source is read from the inode store,
         * so the running kernel sees no writes and mounts such as `/proc` are not visible.
         */
        internal fun copyStoreFileTo(
            store: String,
            path: String,
            output: OutputStream,
            check: () -> Unit,
        ) {
            Rootfs.access.read {
                val meta = Native.browseStat(store, path)
                if (!meta.startsWith("f\t")) throw IOException("Not a regular file: $path")
                val pfd = ParcelFileDescriptor.adoptFd(Native.browseOpen(store, path))
                pfd.use {
                    ParcelFileDescriptor.AutoCloseInputStream(it).use { input ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            check()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                        check()
                    }
                }
            }
        }
    }
}

/** Cancellable export work; the destination stream is checked between blocks. */
internal class ExportBatch {
    @Volatile private var cancelled = false

    fun check() {
        if (cancelled) throw CancellationException()
    }

    fun cancel() {
        cancelled = true
    }
}
