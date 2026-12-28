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
        val nexusUrl = prefs.getString("nexus_url", "") ?: ""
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
        conn.requestMethod = "POST"
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        conn.doOutput = true
        conn.connectTimeout = 15000
        conn.readTimeout = 20000

        val json = JSONObject().apply {
            put("tipo", "texto")
            put("remitente", remitente)
            put("mensaje", mensaje)
        }

        OutputStreamWriter(conn.outputStream, "UTF-8").use { writer ->
            writer.write(json.toString())
            writer.flush()
        }

        if (conn.responseCode == HttpURLConnection.HTTP_OK || conn.responseCode == HttpURLConnection.HTTP_MOVED_TEMP) {
            val respuestaRaw = conn.inputStream.bufferedReader().use { it.readText() }
            val respJson = JSONObject(respuestaRaw)
            return respJson.optString("respuesta", "")
        }
        return null
    }
}
