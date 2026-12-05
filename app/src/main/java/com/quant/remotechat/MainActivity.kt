package com.quant.remotechat

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.*
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.concurrent.thread
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var address: EditText
    private lateinit var token: EditText
    private lateinit var chatInput: EditText
    private lateinit var output: LinearLayout
    private lateinit var folderStatus: TextView
    private var remotePath = ""
    private var pendingDownload = ""
    private val prefs by lazy { getSharedPreferences("remote_chat", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 16, 16, 16)
        }
        page.addView(TextView(this).apply {
            text = "Remote Chat + File Manager"
            textSize = 23f
        })
        folderStatus = TextView(this).apply { textSize = 14f; setPadding(4, 8, 4, 8) }
        page.addView(folderStatus)
        addButton(page, "Choose shared folder on this phone") { chooseFolder() }
        addButton(page, "Start my server") {
            val i = Intent(this, FileServerService::class.java)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
            toast("Server starting on port 8765")
        }
        addButton(page, "Stop my server") {
            stopService(Intent(this, FileServerService::class.java))
            toast("Stop command sent")
        }
        addButton(page, "Show / Copy my server token") {
            val f = java.io.File(filesDir, "peer.token")
            if (!f.exists()) { toast("Start server first"); return@addButton }
            val value = f.readText().trim()
            (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("Server token", value))
            android.app.AlertDialog.Builder(this).setTitle("Your server token")
                .setMessage(value).setPositiveButton("OK", null).show()
        }
        page.addView(TextView(this).apply { text = "Other phone Tailscale address (http://IP:8765)" })
        address = EditText(this).apply {
            hint = "http://100.x.x.x:8765"; setSingleLine(true)
            setText(prefs.getString("address", ""))
        }
        page.addView(address)
        page.addView(TextView(this).apply { text = "Other phone server token" })
        token = EditText(this).apply {
            hint = "Paste the other phone token"; setSingleLine(true)
            setText(prefs.getString("token", ""))
        }
        page.addView(token)
        addButton(page, "Save connection") { saveConnection() }
        addButton(page, "Browse remote files") { remotePath = ""; loadFiles() }
        addButton(page, "Upload file to other phone") { chooseUpload() }
        page.addView(TextView(this).apply { text = "Chat"; textSize = 20f })
        chatInput = EditText(this).apply { hint = "Type a message" }
        page.addView(chatInput)
        addButton(page, "Send message") { sendMessage() }
        addButton(page, "Refresh chat") { loadChat() }
        output = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(ScrollView(this).apply { addView(output) },
            LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(page)
        updateFolderStatus()
        addLine("Choose a shared folder, start the server on both phones, then save the other phone's IP and token.")
    }

    private fun chooseFolder() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 10)
    }

    @Deprecated("Activity result API retained for compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data?.data == null) return
        val uri = data.data!!
        when (requestCode) {
            10 -> {
                val flags = data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                contentResolver.takePersistableUriPermission(uri, flags)
                prefs.edit().putString("shared_tree", uri.toString()).apply()
                updateFolderStatus()
                toast("Shared folder selected. Restart server if it was already running.")
            }
            11 -> uploadFile(uri)
            12 -> saveDownloadedFile(uri, pendingDownload)
        }
    }

    private fun updateFolderStatus() {
        folderStatus.text = if (prefs.getString("shared_tree", null) == null)
            "Shared folder: not selected" else "Shared folder: selected"
    }

    private fun saveConnection() {
        prefs.edit().putString("address", address.text.toString().trim())
            .putString("token", token.text.toString().trim()).apply()
        toast("Connection saved on this phone")
    }

    private fun ready(): Boolean {
        saveConnection()
        if (address.text.toString().trim().isEmpty() || token.text.toString().trim().isEmpty()) {
            toast("Enter the other phone IP and token first")
            return false
        }
        return true
    }

    private fun chooseUpload() {
        if (!ready()) return
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
            .addCategory(Intent.CATEGORY_OPENABLE), 11)
    }

    private fun queryName(uri: Uri): String {
        var name = "upload.bin"
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val index = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) name = c.getString(index)
            }
        }
        return name
    }

    private fun uploadFile(uri: Uri) {
        val name = queryName(uri)
        thread {
            try {
                val bytes = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                val url = endpoint("/api/upload?path=${enc(remotePath)}&name=${enc(name)}")
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 10000
                c.readTimeout = 60000
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("X-Peer-Token", token.text.toString().trim())
                c.setRequestProperty("Content-Type", "application/octet-stream")
                c.setFixedLengthStreamingMode(bytes.size)
                c.outputStream.use { it.write(bytes) }
                val code = c.responseCode
                val stream = if (code in 200..299) c.inputStream else c.errorStream
                val body = stream.bufferedReader().use { it.readText() }
                if (code !in 200..299) throw Exception(body)
                runOnUiThread { toast("Uploaded: $name"); loadFiles() }
            } catch (e: Exception) { showError(e) }
        }
    }

    private fun loadFiles() {
        if (!ready()) return
        thread {
            try {
                val items = JSONObject(request("/api/list?path=${enc(remotePath)}")).getJSONArray("items")
                runOnUiThread {
                    output.removeAllViews()
                    addLine("Remote folder: /$remotePath")
                    if (remotePath.isNotEmpty()) addButton(output, ".. Back") {
                        remotePath = remotePath.substringBeforeLast('/', "")
                        loadFiles()
                    }
                    for (i in 0 until items.length()) {
                        val item = items.getJSONObject(i)
                        val name = item.getString("name")
                        val path = listOf(remotePath, name).filter { it.isNotEmpty() }.joinToString("/")
                        if (item.getBoolean("directory")) {
                            addButton(output, "📁 $name") { remotePath = path; loadFiles() }
                        } else {
                            addButton(output, "⬇ Download: $name") { beginDownload(path) }
                            addButton(output, "Rename: $name") { renameRemote(path, name) }
                            addButton(output, "Delete: $name") { deleteRemote(path) }
                        }
                    }
                    addButton(output, "＋ Create folder here") { createFolder() }
                }
            } catch (e: Exception) { showError(e) }
        }
    }

    private fun beginDownload(path: String) {
        pendingDownload = path
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("*/*")
            .addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_TITLE, path.substringAfterLast('/')), 12)
    }

    private fun saveDownloadedFile(uri: Uri, path: String) {
        thread {
            try {
                val bytes = requestBytes("/api/download?path=${enc(path)}")
                contentResolver.openOutputStream(uri, "w")!!.use { it.write(bytes) }
                runOnUiThread { toast("Download complete") }
            } catch (e: Exception) { showError(e) }
        }
    }

    private fun createFolder() {
        val field = EditText(this).apply { hint = "New folder name" }
        android.app.AlertDialog.Builder(this).setTitle("Create folder").setView(field)
            .setPositiveButton("Create") { _, _ ->
                thread {
                    try {
                        request("/api/mkdir", "POST", JSONObject()
                            .put("parent", remotePath).put("name", field.text.toString().trim()).toString())
                        runOnUiThread { loadFiles() }
                    } catch (e: Exception) { showError(e) }
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun renameRemote(path: String, oldName: String) {
        val field = EditText(this).apply { setText(oldName) }
        android.app.AlertDialog.Builder(this).setTitle("Rename file").setView(field)
            .setPositiveButton("Save") { _, _ ->
                thread {
                    try {
                        request("/api/rename", "POST", JSONObject().put("path", path)
                            .put("name", field.text.toString().trim()).toString())
                        runOnUiThread { loadFiles() }
                    } catch (e: Exception) { showError(e) }
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun deleteRemote(path: String) {
        android.app.AlertDialog.Builder(this).setTitle("Delete file?")
            .setMessage(path).setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                thread {
                    try {
                        request("/api/delete", "POST", JSONObject().put("path", path).toString())
                        runOnUiThread { loadFiles() }
                    } catch (e: Exception) { showError(e) }
                }
            }.show()
    }

    private fun loadChat() {
        if (!ready()) return
        thread {
            try {
                val messages = JSONObject(request("/api/chat")).getJSONArray("messages")
                runOnUiThread {
                    output.removeAllViews()
                    for (i in 0 until messages.length()) {
                        addLine(messages.getJSONObject(i).optString("message"))
                    }
                }
            } catch (e: Exception) { showError(e) }
        }
    }

    private fun sendMessage() {
        if (!ready()) return
        val value = chatInput.text.toString().trim()
        if (value.isEmpty()) return
        thread {
            try {
                request("/api/chat", "POST", JSONObject().put("message", value).toString())
                runOnUiThread { chatInput.setText(""); loadChat() }
            } catch (e: Exception) { showError(e) }
        }
    }

    private fun endpoint(path: String) = address.text.toString().trim().trimEnd('/') + path
    private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")

    private fun request(path: String, method: String = "GET", body: String? = null): String {
        val c = URL(endpoint(path)).openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 30000
        c.requestMethod = method
        c.setRequestProperty("X-Peer-Token", token.text.toString().trim())
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = c.responseCode
        val stream = if (code in 200..299) c.inputStream else c.errorStream
        val result = stream.bufferedReader().use { it.readText() }
        if (code !in 200..299) throw Exception(result)
        return result
    }

    private fun requestBytes(path: String): ByteArray {
        val c = URL(endpoint(path)).openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 60000
        c.setRequestProperty("X-Peer-Token", token.text.toString().trim())
        if (c.responseCode !in 200..299) throw Exception("Download failed: HTTP ${c.responseCode}")
        return c.inputStream.use { it.readBytes() }
    }

    private fun addLine(value: String) {
        output.addView(TextView(this).apply {
            text = value; textSize = 15f; setPadding(8, 8, 8, 8)
        })
    }

    private fun addButton(parent: LinearLayout, label: String, action: () -> Unit) {
        parent.addView(Button(this).apply { text = label; setOnClickListener { action() } })
    }

    private fun toast(value: String) = Toast.makeText(this, value, Toast.LENGTH_LONG).show()
    private fun showError(e: Exception) {
        runOnUiThread { toast(e.message ?: "Connection failed") }
    }
}
