package io.github.mthli.appine

import io.github.mthli.appine.ssh.R

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.UUID

/** The demo's host manager: profiles, encrypted credentials, jump chains and forward rules. */
class SshDemoActivity : AppCompatActivity() {
    private lateinit var list: ListView
    private lateinit var empty: TextView
    private lateinit var adapter: ArrayAdapter<String>
    private var hosts: List<SshHost> = emptyList()

    private val requestLocalNetwork =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = isLightTheme()
            isAppearanceLightNavigationBars = isLightTheme()
        }
        buildUi()
        requestLocalNetworkAccess()
    }

    private fun buildUi() {
        empty = TextView(this).apply {
            setText(R.string.ssh_demo_empty)
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(24), dp(16), dp(24))
        }
        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, mutableListOf<String>())
        list = ListView(this).apply {
            this.adapter = this@SshDemoActivity.adapter
            setOnItemClickListener { _, _, position, _ -> hosts.getOrNull(position)?.let(::connect) }
            setOnItemLongClickListener { _, _, position, _ ->
                hosts.getOrNull(position)?.let(::hostMenu)
                true
            }
        }
        val add = Button(this).apply {
            setText(R.string.ssh_demo_add)
            setOnClickListener { editHost(null) }
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(empty, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(add, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        setContentView(root)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime(),
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        reload()
    }

    private fun requestLocalNetworkAccess() {
        if (Build.VERSION.SDK_INT < 37) return
        val permission = "android.permission.ACCESS_LOCAL_NETWORK"
        if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            requestLocalNetwork.launch(permission)
        }
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun reload() {
        hosts = SshHostStore.load(this)
        adapter.clear()
        adapter.addAll(hosts.map { "${it.name}  ${it.user}@${it.host}:${it.port}" })
        adapter.notifyDataSetChanged()
        empty.isVisible = hosts.isEmpty()
        list.isVisible = hosts.isNotEmpty()
    }

    private fun connect(host: SshHost) {
        startActivity(
            Intent(this, SshTerminalActivity::class.java)
                .putExtra(SshTerminalActivity.EXTRA_HOST, host.id),
        )
    }

    private fun hostMenu(host: SshHost) {
        val items = arrayOf(
            getString(R.string.ssh_demo_edit),
            getString(R.string.ssh_demo_forget_key),
            getString(R.string.ssh_demo_delete),
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(host.name)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> editHost(host)
                    1 -> {
                        SshHostStore.forgetHostKey(this, host.id)
                        Toast.makeText(this, R.string.ssh_demo_forgotten, Toast.LENGTH_SHORT).show()
                    }
                    2 -> confirmDelete(host)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmDelete(host: SshHost) {
        MaterialAlertDialogBuilder(this)
            .setTitle(host.name)
            .setMessage(R.string.ssh_demo_delete)
            .setPositiveButton(R.string.ssh_demo_delete) { _, _ ->
                SshHostStore.delete(this, host)
                reload()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun editHost(existing: SshHost?) {
        val name = field(R.string.ssh_demo_name, existing?.name.orEmpty())
        val host = field(R.string.ssh_demo_host, existing?.host.orEmpty())
        val port = field(
            R.string.ssh_demo_port,
            (existing?.port ?: 22).toString(),
            inputType = InputType.TYPE_CLASS_NUMBER,
        )
        val user = field(R.string.ssh_demo_user, existing?.user.orEmpty())
        val jumps = field(R.string.ssh_demo_jumps, existing?.jumps.orEmpty())
        val password = field(
            R.string.ssh_demo_password,
            SshSecretStore.get(this, existing?.id ?: "", "password").orEmpty(),
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        )
        val key = field(
            R.string.ssh_demo_key,
            SshSecretStore.get(this, existing?.id ?: "", "key").orEmpty(),
            multiline = true,
        )
        val passphrase = field(
            R.string.ssh_demo_passphrase,
            SshSecretStore.get(this, existing?.id ?: "", "passphrase").orEmpty(),
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        )
        val forwards = field(
            R.string.ssh_demo_forwards,
            existing?.forwards.orEmpty(),
            multiline = true,
        )
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
            listOf(name, host, port, user, jumps, password, key, passphrase, forwards).forEach {
                addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }
        val scroll = ScrollView(this).apply {
            addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(if (existing == null) R.string.ssh_demo_add else R.string.ssh_demo_edit)
            .setView(scroll)
            .setPositiveButton(R.string.ssh_demo_save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (saveHost(existing, name, host, port, user, jumps, password, key, passphrase, forwards)) {
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    private fun saveHost(
        existing: SshHost?,
        nameField: EditText,
        hostField: EditText,
        portField: EditText,
        userField: EditText,
        jumpsField: EditText,
        passwordField: EditText,
        keyField: EditText,
        passphraseField: EditText,
        forwardsField: EditText,
    ): Boolean {
        val address = hostField.text.toString().trim()
        val user = userField.text.toString().trim()
        val port = portField.text.toString().trim().toIntOrNull()
        if (address.isEmpty() || user.isEmpty()) {
            Toast.makeText(this, R.string.ssh_demo_required, Toast.LENGTH_SHORT).show()
            return false
        }
        if (port == null || port !in 1..65535) {
            Toast.makeText(this, R.string.ssh_demo_bad_port, Toast.LENGTH_SHORT).show()
            return false
        }
        val name = nameField.text.toString().trim().ifEmpty { address }
        val jumps = jumpsField.text.toString().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val forwardsText = forwardsField.text.toString().trim()
        if (forwardsText.isNotEmpty() && runCatching { SshForward.parse(forwardsText) }.isFailure) {
            Toast.makeText(this, R.string.ssh_demo_bad_forward, Toast.LENGTH_SHORT).show()
            return false
        }
        if (jumps.any { !hosts.any { candidate -> candidate.name == it && candidate.id != existing?.id } }) {
            val missing = jumps.first { jump -> hosts.none { it.name == jump && it.id != existing?.id } }
            Toast.makeText(this, getString(R.string.ssh_demo_unknown_jump, missing), Toast.LENGTH_SHORT).show()
            return false
        }
        if (hosts.any { it.id != existing?.id && it.name == name }) {
            Toast.makeText(this, R.string.ssh_demo_duplicate, Toast.LENGTH_SHORT).show()
            return false
        }
        val others = hosts.filter { it.id != existing?.id }
        val map = others.associate { it.name to it.jumpNames() }.toMutableMap()
        map[name] = jumps
        if (jumps.any { jump -> reaches(jump, name, map, mutableSetOf()) }) {
            Toast.makeText(this, R.string.ssh_demo_cycle, Toast.LENGTH_SHORT).show()
            return false
        }
        val password = passwordField.text.toString()
        val key = keyField.text.toString().trim()
        if (password.isEmpty() && key.isEmpty()) {
            Toast.makeText(this, R.string.ssh_demo_required, Toast.LENGTH_SHORT).show()
            return false
        }
        val id = existing?.id ?: UUID.randomUUID().toString()
        SshHostStore.upsert(
            this,
            SshHost(
                id,
                name,
                address,
                port,
                user,
                jumps.joinToString(","),
                forwardsText,
            ),
        )
        if (key.isNotEmpty()) {
            SshSecretStore.put(this, id, "key", key)
            SshSecretStore.put(this, id, "passphrase", passphraseField.text.toString())
            SshSecretStore.put(this, id, "password", null)
        } else {
            SshSecretStore.put(this, id, "password", password)
            SshSecretStore.put(this, id, "key", null)
            SshSecretStore.put(this, id, "passphrase", null)
        }
        reload()
        return true
    }

    private fun reaches(start: String, goal: String, map: Map<String, List<String>>, seen: MutableSet<String>): Boolean {
        if (start == goal) return true
        if (!seen.add(start)) return false
        return map[start].orEmpty().any { reaches(it, goal, map, seen) }
    }

    private fun field(hint: Int, value: String, inputType: Int = InputType.TYPE_CLASS_TEXT, multiline: Boolean = false) =
        EditText(this).apply {
            setHint(hint)
            setText(value)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            this.inputType = if (multiline) inputType or InputType.TYPE_TEXT_FLAG_MULTI_LINE else inputType
            setSingleLine(!multiline)
            if (multiline) {
                minLines = 3
                gravity = Gravity.TOP or Gravity.START
            }
        }
}