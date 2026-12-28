package com.insperu.bot

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

class WhatsAppListenerService : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        // Escucha solo WhatsApp Business (com.whatsapp.w4b)
        if (sbn.packageName != "com.whatsapp.w4b") return

        val extras = sbn.notification.extras
        val remitente = extras.getString(Notification.EXTRA_TITLE) ?: return
        val mensaje = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: return

      // Ignora resúmenes de varios mensajes o vacíos
     if (mensaje.contains("mensajes nuevos") || mensaje.isBlank()) return

     val prefs = getSharedPreferences("insperu_prefs", Context.MODE_PRIVATE)
     val nexusUrl = prefs.getString("nexus_url", "")?.trim() ?: ""
     if (nexusUrl.isBlank()) return

     // Si llega una foto, guardamos el remitente para que ImageWatcherService sepa de quién es
     val msgLower = mensaje.lowercase()
     if (msgLower.contains("foto") || msgLower.contains("📷") || msgLower.contains("imagen")) {
         prefs.edit()
             .putString("ultimo_sender_foto", remitente)
             .putLong("ultimo_sender_foto_ts", System.currentTimeMillis())
             .apply()
         // NO la enviamos como texto plano para evitar que Nexus la confunda con un pago
         return
     }

        val prefs = getSharedPreferences("insperu_prefs", Context.MODE_PRIVATE)
        val nexusUrl = prefs.getString("nexus_url", "")?.trim() ?: ""
        if (nexusUrl.isBlank()) return

        val accionResponder = buscarAccionResponder(sbn.notification) ?: return

        Thread {
            try {
                val respuesta = enviarANexus(nexusUrl, remitente, mensaje)
                if (!respuesta.isNullOrBlank()) {
                    responderNotificacion(accionResponder, respuesta)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }.start()
    }

    private fun buscarAccionResponder(notification: Notification): Notification.Action? {
        val actions = notification.actions ?: return null
        for (action in actions) {
            if (action.remoteInputs != null && action.remoteInputs.isNotEmpty()) {
                return action
            }
        }
        return null
    }

    private fun responderNotificacion(action: Notification.Action, textoRespuesta: String) {
        val intent = Intent()
        val bundle = Bundle()
        for (remoteInput in action.remoteInputs) {
            bundle.putCharSequence(remoteInput.resultKey, textoRespuesta)
        }
        RemoteInput.addResultsToIntent(action.remoteInputs, intent, bundle)
        action.actionIntent.send(this, 0, intent)
    }

    private fun enviarANexus(urlStr: String, remitente: String, mensaje: String): String? {
        val url = URL(urlStr)
        val conn = url.openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.requestMethod = "POST"
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        conn.doOutput = true
        conn.connectTimeout = 20000
        conn.readTimeout = 30000

        // Campos exactos que espera Código.gs (NEXUS_WA_parseWhatsAuto_)
        val json = JSONObject().apply {
            put("app", "InsperuBot")
            put("sender", remitente)
            put("message", mensaje)
            put("group_name", "")
        }

        OutputStreamWriter(conn.outputStream, "UTF-8").use { writer ->
            writer.write(json.toString())
            writer.flush()
        }

        var responseCode = conn.responseCode
        var respuestaRaw = ""

        if (responseCode == HttpURLConnection.HTTP_MOVED_TEMP ||
            responseCode == HttpURLConnection.HTTP_MOVED_PERM ||
            responseCode == 303
        ) {
            val redirectUrl = conn.getHeaderField("Location")
            conn.disconnect()
            if (!redirectUrl.isNullOrBlank()) {
                val getConn = URL(redirectUrl).openConnection() as HttpURLConnection
                getConn.requestMethod = "GET"
                getConn.connectTimeout = 20000
                getConn.readTimeout = 30000
                if (getConn.responseCode == HttpURLConnection.HTTP_OK) {
                    respuestaRaw = getConn.inputStream.bufferedReader().use { it.readText() }
                }
                getConn.disconnect()
            }
        } else if (responseCode == HttpURLConnection.HTTP_OK) {
            respuestaRaw = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
        } else {
            conn.disconnect()
            return null
        }

        if (respuestaRaw.isBlank()) return null

        val respJson = JSONObject(respuestaRaw)
        // Lee "reply" (o "respuesta" por compatibilidad)
        val reply = respJson.optString("reply", "")
        return if (reply.isNotBlank()) reply else respJson.optString("respuesta", "")
    }
}
