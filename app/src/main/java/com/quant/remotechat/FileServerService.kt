package com.quant.remotechat

import android.app.*
import android.content.Intent
import android.os.Build
import android.os.IBinder
import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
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
            val shared = File(getExternalFilesDir(null), "Shared").apply { mkdirs() }
            val tokenFile = File(filesDir, "peer.token")
            val token = if (tokenFile.exists()) tokenFile.readText()
                else UUID.randomUUID().toString().also { tokenFile.writeText(it) }
            server = PeerServer(shared, File(filesDir, "chat.jsonl"), token)
            server!!.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
        }
        val notification = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, "peer_server")
                .setContentTitle("Remote Chat & Files")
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

    override fun onDestroy() {
        server?.stop()
        server = null
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
}

private class PeerServer(
    private val root: File,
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
                    val folder = safe(session.parameters["path"]?.firstOrNull().orEmpty())
                    require(folder.isDirectory) { "Folder not found" }
                    val items = JSONArray()
                    folder.listFiles()?.sortedBy { it.name.lowercase() }?.forEach {
                        items.put(JSONObject().put("name", it.name)
                            .put("directory", it.isDirectory).put("size", it.length()))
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
                    val file = safe(session.parameters["path"]?.firstOrNull().orEmpty())
                    require(file.isFile) { "File not found" }
                    newChunkedResponse(Response.Status.OK, "application/octet-stream", file.inputStream())
                }
                session.uri == "/api/upload" && session.method == Method.POST -> {
                    val name = File(session.parameters["name"]?.firstOrNull() ?: "upload.bin").name
                    val dest = safe(name)
                    FileOutputStream(dest).use { session.inputStream.copyTo(it) }
                    json(JSONObject().put("ok", true).put("name", name))
                }
                session.uri == "/api/mkdir" && session.method == Method.POST -> {
                    val f = safe(JSONObject(readBody(session)).getString("path"))
                    json(JSONObject().put("ok", f.mkdirs() || f.isDirectory))
                }
                session.uri == "/api/rename" && session.method == Method.POST -> {
                    val b = JSONObject(readBody(session))
                    val f = safe(b.getString("path"))
                    val newName = File(b.getString("name")).name
                    json(JSONObject().put("ok", f.renameTo(File(f.parentFile, newName))))
                }
                session.uri == "/api/delete" && session.method == Method.POST -> {
                    val f = safe(JSONObject(readBody(session)).getString("path"))
                    json(JSONObject().put("ok", f.deleteRecursively()))
                }
                else -> json(JSONObject().put("error", "Not found"), Response.Status.NOT_FOUND)
            }
        } catch (e: Exception) {
            json(JSONObject().put("error", e.message ?: "Request failed"), Response.Status.BAD_REQUEST)
        }
    }

    private fun safe(relative: String): File {
        val base = root.canonicalFile
        val target = File(base, relative).canonicalFile
        require(target.path == base.path || target.path.startsWith(base.path + File.separator)) {
            "Invalid path"
        }
        return target
    }

    private fun readBody(session: IHTTPSession): String {
        val length = session.headers["content-length"]?.toIntOrNull() ?: 0
        require(length in 1..65536) { "Invalid request size" }
        return session.inputStream.bufferedReader().readText()
    }

    private fun json(data: JSONObject, status: Response.IStatus = Response.Status.OK): Response =
        newFixedLengthResponse(status, "application/json; charset=utf-8", data.toString())
}
