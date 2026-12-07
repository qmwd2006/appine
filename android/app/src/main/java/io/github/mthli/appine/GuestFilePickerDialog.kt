package io.github.mthli.appine

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.IOException
import kotlin.concurrent.read
import kotlin.concurrent.thread

/** A small read-only picker over the guest inode store, rooted at [initialDir]. */
internal class GuestFilePickerDialog(
    private val context: Context,
    initialDir: String,
    private val onPicked: (TerminalExports.Source) -> Unit,
    private val onCancel: () -> Unit,
) {
    private data class Entry(val path: String, val name: String, val directory: Boolean)

    private val list = ListView(context)
    private val adapter = ArrayAdapter<String>(context, android.R.layout.simple_list_item_1)
    private val entries = ArrayList<Entry>()
    private val main = Handler(Looper.getMainLooper())

    private var dir = initialDir
    private var dialog: AlertDialog? = null
    private var picked = false
    private var loadGeneration = 0

    fun show() {
        if (dialog != null) return
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ ->
            val entry = entries.getOrNull(position) ?: return@setOnItemClickListener
            if (entry.directory) {
                dir = entry.path
                load()
            } else {
                picked = true
                dialog?.dismiss()
                val mime = Documents.guessType(entry.name) ?: "application/octet-stream"
                onPicked(TerminalExports.Source(entry.path, entry.name, mime))
            }
        }

        val created = MaterialAlertDialogBuilder(context)
            .setTitle(label(dir))
            .setView(list)
            .setNegativeButton(R.string.export_up, null)
            .setPositiveButton(R.string.close, null)
            .create()
        dialog = created
        Privacy.protect(created)
        created.setOnShowListener {
            created.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { up() }
        }
        created.setOnDismissListener {
            if (!picked) onCancel()
        }
        created.show()
        load()
    }

    private fun up() {
        if (dir == "/") return
        dir = dir.substringBeforeLast('/').ifEmpty { "/" }
        load()
    }

    fun dismiss() {
        dialog?.dismiss()
    }

    private fun load() {
        val target = dir
        val generation = ++loadGeneration
        list.isEnabled = false
        thread(name = "terminal-export-browse") {
            val listing = runCatching {
                Rootfs.access.read {
                    if (!Rootfs.isReady(context)) throw IOException("The filesystem is not ready")
                    Native.browseList(Rootfs.store(context).path, target)
                }
            }
            main.post {
                if (generation != loadGeneration || picked) return@post
                list.isEnabled = true
                listing.onSuccess { lines ->
                    val next = ArrayList<Entry>()
                    for (line in lines) {
                        val rawName = line.substringBefore('\t')
                        val meta = line.substringAfter('\t', "")
                        val path = Documents.child(target, rawName)
                        val name = Documents.displayName(path)
                        when {
                            meta.startsWith("d\t") -> next += Entry(path, name, true)
                            meta.startsWith("f\t") -> next += Entry(path, name, false)
                        }
                    }
                    next.sortWith(compareByDescending<Entry> { it.directory }.thenBy { it.name.lowercase() })
                    entries.clear()
                    entries.addAll(next)
                    adapter.clear()
                    if (entries.isEmpty()) {
                        adapter.add(context.getString(R.string.export_empty))
                    } else {
                        entries.forEach { adapter.add(it.name + if (it.directory) "/" else "") }
                    }
                    adapter.notifyDataSetChanged()
                    dialog?.setTitle(label(target))
                    dialog?.getButton(AlertDialog.BUTTON_NEGATIVE)?.isEnabled = target != "/"
                }.onFailure { error ->
                    entries.clear()
                    adapter.clear()
                    adapter.add(context.getString(R.string.export_read_failed))
                    adapter.notifyDataSetChanged()
                    dialog?.setTitle(label(target))
                    Toast.makeText(context, error.message ?: context.getString(R.string.export_read_failed), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun label(path: String): String = if (path == "/") "/" else Documents.displayName(path)
}
