package com.quant.remotechat

import android.app.*
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.documentfile.provider.DocumentFile
import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.util.UUID

class FileServerService : Service() {
    private var server: PeerServer? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel("peer_server", "Peer server", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (server == null) {
            val tokenFile = File(filesDir, "peer.token")
            val token = if (tokenFile.exists()) tokenFile.readText().trim()
                else UUID.randomUUID().toString().also { tokenFile.writeText(it) }
            val tree = getSharedPreferences("remote_chat", MODE_PRIVATE).getString("shared_tree", null)
            server = PeerServer(this, tree?.let { Uri.parse(it) }, File(filesDir, "chat.jsonl"), token)
            server!!.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
        }
        val notification = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, "peer_server").setContentTitle("Remote Chat & Files")
                .setContentText("Server running on port 8765")
                .setSmallIcon(android.R.drawable.stat_sys_upload_done).build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this).setContentTitle("Remote Chat & Files")
                .setContentText("Server running on port 8765")
                .setSmallIcon(android.R.drawable.stat_sys_upload_done).build()
        }
        startForeground(7, notification)
        return START_STICKY
    }

    override fun onDestroy() { server?.stop(); server = null; super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null
}

private class PeerServer(
    private val service: FileServerService,
    private val treeUri: Uri?,
    private val chatFile: File,
    private val token: String
) : NanoHTTPD(8765) {
    override fun serve(session: IHTTPSession): Response {
        if (session.uri == "/api/health") return json(JSONObject().put("ok", true))
        if (session.headers["x-peer-token"] != token) {
            return json(JSONObject().put("error", "Unauthorized"), Response.Status.UNAUTHORIZED)
        }
        return try {
            when {
                session.uri == "/api/list" -> {
                    val folder = resolve(session.parameters["path"]?.firstOrNull().orEmpty())
                    require(folder.isDirectory) { "Folder not found" }
                    val items = JSONArray()
                    folder.listFiles().sortedBy { it.name?.lowercase() }.forEach { file ->
                        items.put(JSONObject().put("name", file.name ?: "")
                            .put("directory", file.isDirectory).put("size", file.length())
                            .put("mimeType", file.type ?: ""))
                    }
                    json(JSONObject().put("items", items))
                }
                session.uri == "/api/chat" && session.method == Method.GET -> {
                    val messages = JSONArray()
                    if (chatFile.exists()) chatFile.forEachLine { line ->
                        runCatching { messages.put(JSONObject(line)) }
                    }
                    json(JSONObject().put("messages", messages))
                }
                session.uri == "/api/chat" && session.method == Method.POST -> {
                    val text = JSONObject(readBody(session)).optString("message").trim()
                    require(text.isNotBlank() && text.length <= 4000) { "Invalid message" }
                    val item = JSONObject().put("message", text).put("time", System.currentTimeMillis())
                    chatFile.appendText(item.toString() + "\n")
                    json(item)
                }
                session.uri == "/api/download" -> {
                    val file = resolve(session.parameters["path"]?.firstOrNull().orEmpty())
                    require(file.isFile) { "File not found" }
                    val input = service.contentResolver.openInputStream(file.uri) ?: error("Cannot read file")
                    newChunkedResponse(Response.Status.OK, file.type ?: "application/octet-stream", input)
                }
                session.uri == "/api/upload" && session.method == Method.POST -> {
                    val path = session.parameters["path"]?.firstOrNull().orEmpty()
                    val name = File(session.parameters["name"]?.firstOrNull() ?: "upload.bin").name
                    val folder = resolve(path)
                    require(folder.isDirectory) { "Folder not found" }
                    val temp = HashMap<String, String>()
                    session.parseBody(temp)
                    val tempPath = temp["postData"] ?: error("Upload body missing")
                    val mime = session.headers["content-type"]?.substringBefore(';') ?: "application/octet-stream"
                    val target = folder.createFile(mime, name) ?: error("Cannot create file")
                    service.contentResolver.openOutputStream(target.uri, "w")!!.use { out ->
                        FileInputStream(tempPath).use { it.copyTo(out) }
                    }
                    File(tempPath).delete()
                    json(JSONObject().put("ok", true).put("name", name))
                }
                session.uri == "/api/mkdir" && session.method == Method.POST -> {
                    val b = JSONObject(readBody(session))
                    val parent = resolve(b.optString("parent", ""))
                    val name = File(b.getString("name")).name
                    json(JSONObject().put("ok", parent.createDirectory(name) != null))
                }
                session.uri == "/api/rename" && session.method == Method.POST -> {
                    val b = JSONObject(readBody(session))
                    val file = resolve(b.getString("path"))
                    json(JSONObject().put("ok", file.renameTo(File(b.getString("name")).name)))
                }
                session.uri == "/api/delete" && session.method == Method.POST -> {
                    val file = resolve(JSONObject(readBody(session)).getString("path"))
                    json(JSONObject().put("ok", file.delete()))
                }
                else -> json(JSONObject().put("error", "Not found"), Response.Status.NOT_FOUND)
            }
        } catch (e: Exception) {
            json(JSONObject().put("error", e.message ?: "Request failed"), Response.Status.BAD_REQUEST)
        }
    }

    private fun resolve(relative: String): DocumentFile {
        val uri = treeUri ?: error("Choose a shared folder in the app, then restart the server")
        var current = DocumentFile.fromTreeUri(service, uri) ?: error("Shared folder permission unavailable")
        if (relative.isBlank()) return current
        for (part in relative.split('/')) {
            require(part.isNotBlank() && part != "." && part != "..") { "Invalid path" }
            current = current.findFile(part) ?: error("Path not found: $part")
        }
        return current
    }

    private fun readBody(session: IHTTPSession): String {
        val temp = HashMap<String, String>()
        session.parseBody(temp)
        return temp["postData"] ?: error("Request body missing")
    }

    private fun json(data: JSONObject, status: Response.IStatus = Response.Status.OK): Response =
        newFixedLengthResponse(status, "application/json; charset=utf-8", data.toString())
}
