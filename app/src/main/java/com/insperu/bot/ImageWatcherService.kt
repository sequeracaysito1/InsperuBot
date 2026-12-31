package com.insperu.bot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.os.FileObserver
import android.os.IBinder
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

class ImageWatcherService : Service() {

    private var fileObserver: FileObserver? = null
    private val CHANNEL_ID = "insperu_bot_channel"

    override fun onCreate() {
        super.onCreate()
        crearCanalNotificacion()
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("InsperuBot Activo")
            .setContentText("Vigilando imágenes de WhatsApp Business 24/7")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .build()
        startForeground(1, notification)
        iniciarVigilancia()
    }

    private fun crearCanalNotificacion() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Servicio InsperuBot",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun iniciarVigilancia() {
        val baseDir = Environment.getExternalStorageDirectory()
        val waImagesDir = File(
            baseDir,
            "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Images"
        )
        if (!waImagesDir.exists()) return

        fileObserver = object : FileObserver(waImagesDir.absolutePath, CREATE or MOVED_TO) {
            override fun onEvent(event: Int, path: String?) {
                if (path == null) return
                if (!path.endsWith(".jpg", true) && !path.endsWith(".jpeg", true) && !path.endsWith(".png", true)) return
                val archivo = File(waImagesDir, path)
                Thread {
                    Thread.sleep(1500)
                    if (archivo.exists() && archivo.length() > 0) {
                        enviarImagenANexus(archivo)
                    }
                }.start()
            }
        }
        fileObserver?.startWatching()
    }

    private fun enviarImagenANexus(archivo: File) {
        val prefs = getSharedPreferences("insperu_prefs", Context.MODE_PRIVATE)
        val nexusUrl = prefs.getString("nexus_url", "")?.trim() ?: ""
        if (nexusUrl.isBlank()) return

        val sender = prefs.getString("ultimo_sender_foto", "") ?: ""
        val ts = prefs.getLong("ultimo_sender_foto_ts", 0L)
        if (sender.isBlank() || (System.currentTimeMillis() - ts) > 30000L) return

        try {
            val bytes = archivo.readBytes()
            val base64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            val mimeType = if (archivo.name.endsWith(".png", true)) "image/png" else "image/jpeg"

            val url = URL(nexusUrl)
            val conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.requestMethod = "POST"
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            conn.doOutput = true
            conn.connectTimeout = 20000
            conn.readTimeout = 35000

            val json = JSONObject().apply {
                put("app", "InsperuBot")
                put("tipo", "imagen")
                put("sender", sender)
                put("mimeType", mimeType)
                put("base64", base64)
            }

            OutputStreamWriter(conn.outputStream, "UTF-8").use { writer ->
                writer.write(json.toString())
                writer.flush()
            }

            val code = conn.responseCode
            var respuestaRaw = ""

            if (code == HttpURLConnection.HTTP_MOVED_TEMP || code == HttpURLConnection.HTTP_MOVED_PERM || code == 303) {
                val redirectUrl = conn.getHeaderField("Location")
                conn.disconnect()
                if (!redirectUrl.isNullOrBlank()) {
                    val getConn = URL(redirectUrl).openConnection() as HttpURLConnection
                    getConn.requestMethod = "GET"
                    getConn.connectTimeout = 20000
                    getConn.readTimeout = 35000
                    if (getConn.responseCode == HttpURLConnection.HTTP_OK) {
                        respuestaRaw = getConn.inputStream.bufferedReader().use { it.readText() }
                    }
                    getConn.disconnect()
                }
            } else if (code == HttpURLConnection.HTTP_OK) {
                respuestaRaw = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
            } else {
                conn.disconnect()
                return
            }

            if (respuestaRaw.isNotBlank()) {
                val respJson = JSONObject(respuestaRaw)
                val reply = respJson.optString("reply", "")
                    .ifBlank { respJson.optString("respuesta", "") }
                if (reply.isNotBlank()) {
                    WhatsAppListenerService.responderAUltimoSenderFoto(this, sender, reply)
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    override fun onDestroy() {
        fileObserver?.stopWatching()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
