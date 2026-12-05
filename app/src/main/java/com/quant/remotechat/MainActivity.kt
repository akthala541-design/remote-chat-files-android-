package com.quant.remotechat

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.*
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var peerAddress: EditText
    private lateinit var peerToken: EditText
    private lateinit var message: EditText
    private lateinit var results: LinearLayout
    private lateinit var myTokenView: TextView
    private var currentPath = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 16, 16, 16)
        }
        page.addView(TextView(this).apply {
            text = "Remote Chat + File Server"
            textSize = 22f
        })
        page.addView(Button(this).apply {
            text = "Start my server"
            setOnClickListener {
                val intent = Intent(this@MainActivity, FileServerService::class.java)
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
                Toast.makeText(this@MainActivity, "Server starting on port 8765", Toast.LENGTH_LONG).show()
            }
        })
        page.addView(Button(this).apply {
            text = "Stop my server"
            setOnClickListener {
                val stopped = stopService(Intent(this@MainActivity, FileServerService::class.java))
                Toast.makeText(
                    this@MainActivity,
                    if (stopped) "Server stopped" else "Server was not running",
                    Toast.LENGTH_LONG
                ).show()
            }
        })
        page.addView(TextView(this).apply {
            text = "My server token (share only with your other phone)"
            textSize = 16f
        })
        myTokenView = TextView(this).apply {
            text = "Press Show my token after starting the server."
            textSize = 14f
            setPadding(8, 8, 8, 8)
        }
        page.addView(myTokenView)
        page.addView(Button(this).apply {
            text = "Show my server token"
            setOnClickListener { showMyToken(false) }
        })
        page.addView(Button(this).apply {
            text = "Copy my server token"
            setOnClickListener { showMyToken(true) }
        })
        page.addView(TextView(this).apply { text = "Other phone Tailscale address" })
        peerAddress = EditText(this).apply { hint = "http://100.x.x.x:8765"; setSingleLine(true) }
        page.addView(peerAddress)
        peerToken = EditText(this).apply { hint = "Other phone server token"; setSingleLine(true) }
        page.addView(peerToken)
        page.addView(Button(this).apply {
            text = "Browse remote folders"
            setOnClickListener { currentPath = ""; loadFiles() }
        })
        page.addView(TextView(this).apply { text = "Chat"; textSize = 20f })
        message = EditText(this).apply { hint = "Type a message" }
        page.addView(message)
        page.addView(Button(this).apply { text = "Send message"; setOnClickListener { sendMessage() } })
        page.addView(Button(this).apply { text = "Refresh chat"; setOnClickListener { loadChat() } })
        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(results) }
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(page)
        addText("Start the server on both phones. Connect using the other phone's Tailscale IP and token.")
    }

    private fun showMyToken(copy: Boolean) {
        val tokenFile = File(filesDir, "peer.token")
        if (!tokenFile.exists()) {
            myTokenView.text = "Server token is not ready. Press Start my server first, then try again."
            Toast.makeText(this, "Start the server first", Toast.LENGTH_LONG).show()
            return
        }
        val token = tokenFile.readText().trim()
        if (token.isEmpty()) {
            myTokenView.text = "Token is empty. Restart the server and try again."
            return
        }
        myTokenView.text = token
        if (copy) {
            val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("My server token", token))
            Toast.makeText(this, "Server token copied", Toast.LENGTH_SHORT).show()
        }
    }

    private fun request(path: String, method: String = "GET", body: String? = null): String {
        val url = peerAddress.text.toString().trim().trimEnd('/') + path
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 7000
        conn.readTimeout = 12000
        conn.requestMethod = method
        conn.setRequestProperty("X-Peer-Token", peerToken.text.toString().trim())
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body.toByteArray()) }
        }
        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        return stream.bufferedReader().use { it.readText() }
    }

    private fun loadFiles(): Thread = thread {
        try {
            val encoded = java.net.URLEncoder.encode(currentPath, "UTF-8")
            val array = JSONObject(request("/api/list?path=$encoded")).getJSONArray("items")
            runOnUiThread {
                results.removeAllViews()
                if (currentPath.isNotEmpty()) addButton(".. Back") {
                    currentPath = currentPath.substringBeforeLast('/', "")
                    loadFiles()
                }
                for (i in 0 until array.length()) {
                    val item = array.getJSONObject(i)
                    val name = item.getString("name")
                    val isFolder = item.getBoolean("directory")
                    addButton((if (isFolder) "Folder: " else "File: ") + name) {
                        if (isFolder) {
                            currentPath = listOf(currentPath, name).filter { it.isNotEmpty() }.joinToString("/")
                            loadFiles()
                        } else {
                            Toast.makeText(this, "Remote file path: $currentPath/$name", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        } catch (e: Exception) { showError(e) }
    }

    private fun loadChat() = thread {
        try {
            val array = JSONObject(request("/api/chat")).getJSONArray("messages")
            runOnUiThread {
                results.removeAllViews()
                for (i in 0 until array.length()) addText(array.getJSONObject(i).optString("message"))
            }
        } catch (e: Exception) { showError(e) }
    }

    private fun sendMessage() {
        val text = message.text.toString().trim()
        if (text.isEmpty()) return
        thread {
            try {
                request("/api/chat", "POST", JSONObject().put("message", text).toString())
                runOnUiThread { message.setText(""); loadChat() }
            } catch (e: Exception) { showError(e) }
        }
    }

    private fun addText(value: String) {
        results.addView(TextView(this).apply { text = value; textSize = 16f; setPadding(8, 8, 8, 8) })
    }

    private fun addButton(value: String, action: () -> Unit) {
        results.addView(Button(this).apply { text = value; setOnClickListener { action() } })
    }

    private fun showError(error: Exception) {
        runOnUiThread {
            Toast.makeText(this, error.message ?: "Connection failed", Toast.LENGTH_LONG).show()
        }
    }
}
