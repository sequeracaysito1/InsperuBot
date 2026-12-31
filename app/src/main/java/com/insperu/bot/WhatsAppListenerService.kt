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

    companion object {
        @Volatile private var lastBotText: String = ""
        @Volatile private var lastBotSentAt: Long = 0L

        @Volatile private var lastFotoAction: Notification.Action? = null
        @Volatile private var lastFotoSender: String = ""
        @Volatile private var lastFotoAt: Long = 0L

        fun registrarEnvioDelBot(texto: String) {
            lastBotText = texto.trim()
            lastBotSentAt = System.currentTimeMillis()
        }

        fun responderAUltimoSenderFoto(context: Context, sender: String, textoRespuesta: String): Boolean {
            if (textoRespuesta.isBlank()) return false
            val action = lastFotoAction ?: return false
            val ahora = System.currentTimeMillis()
            if ((ahora - lastFotoAt) > 120_000L) return false

            val s1 = sender.replace(Regex("\\D"), "")
            val s2 = lastFotoSender.replace(Regex("\\D"), "")
            if (s1.isNotEmpty() && s2.isNotEmpty() && s1 != s2 && !s1.endsWith(s2) && !s2.endsWith(s1)) {
                return false
            }

            return try {
                registrarEnvioDelBot(textoRespuesta)
                val intent = Intent()
                val bundle = Bundle()
                for (remoteInput in action.remoteInputs) {
                    bundle.putCharSequence(remoteInput.resultKey, textoRespuesta)
                }
                RemoteInput.addResultsToIntent(action.remoteInputs, intent, bundle)
                action.actionIntent.send(context, 0, intent)
                true
            } catch (e: Exception) {
                e.printStackTrace()
                false
            }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName != "com.whatsapp.w4b") return

        val extras = sbn.notification.extras
        val remitente = extras.getString(Notification.EXTRA_TITLE) ?: return
        val mensaje = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: return

        if (mensaje.contains("mensajes nuevos") || mensaje.isBlank()) return

        // Ignora conversaciones de grupo (ej. "INSTRUCTORES APICSEG: ~ arguvildo@gmail.com")
        val esGrupo = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false) ||
            remitente.contains(": ~") ||
            (remitente.contains(":") && !remitente.startsWith("+") && !remitente.any { it.isDigit() })
        if (esGrupo) return

        val prefs = getSharedPreferences("insperu_prefs", Context.MODE_PRIVATE)
        val nexusUrl = prefs.getString("nexus_url", "")?.trim() ?: ""
        if (nexusUrl.isBlank()) return

        val msgTrim = mensaje.trim()

        // Detecta mensajes salientes manuales ("Tú:" / "You:")
        // o respuestas que terminan en "IA" o "AI" incluso con espacios, puntos o emojis (ej. "IA ✨")
        val esSalienteManual = msgTrim.startsWith("Tú:") || msgTrim.startsWith("Tu:") || msgTrim.startsWith("You:")
        val patronIAFinal = Regex("""(?i)(?:•|\-|·|\|)?\s*\b(?:IA|AI)\b[\s\p{So}\p{Sk}\p{P}]*$""")
        val terminaEnIA = patronIAFinal.containsMatchIn(msgTrim)

        if (esSalienteManual || terminaEnIA) {
            val textoLimpio = msgTrim
                .removePrefix("Tú:")
                .removePrefix("Tu:")
                .removePrefix("You:")
                .replace(patronIAFinal, "")
                .trim()

            val ahora = System.currentTimeMillis()
            // Si coincide con lo que envió el bot hace menos de 10 s, lo ignora
            if (textoLimpio == lastBotText && (ahora - lastBotSentAt) < 10_000L) {
                return
            }
            // Envía la respuesta saliente limpia a NEXUS_APRENDIZAJE (estilo y tono)
            if (textoLimpio.length >= 15) {
                Thread {
                    enviarAprendizajeOutbound(nexusUrl, textoLimpio, remitente)
                }.start()
            }
            if (esSalienteManual) {
                val soloDigitos = remitente.replace(Regex("\\D"), "")
                if (soloDigitos.length >= 9) {
                    Thread {
                        enviarPausaHumano(nexusUrl, soloDigitos)
                    }.start()
                }
            }
            return
        }

        val accionResponder = buscarAccionResponder(sbn.notification)

        // Si llega una foto, guardamos el remitente Y la acción para poder responder cuando Gemini devuelva el texto
        val msgLower = mensaje.lowercase()
        if (msgLower.contains("foto") || msgLower.contains("📷") || msgLower.contains("imagen")) {
            prefs.edit()
                .putString("ultimo_sender_foto", remitente)
                .putLong("ultimo_sender_foto_ts", System.currentTimeMillis())
                .apply()

            if (accionResponder != null) {
                lastFotoAction = accionResponder
                lastFotoSender = remitente
                lastFotoAt = System.currentTimeMillis()
            }
            return
        }

        if (accionResponder == null) return

        Thread {
            try {
                val respuesta = enviarANexus(nexusUrl, remitente, mensaje)
                if (!respuesta.isNullOrBlank()) {
                    registrarEnvioDelBot(respuesta)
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

    private fun enviarAprendizajeOutbound(urlStr: String, replyText: String, questionRef: String) {
        try {
            val url = URL(urlStr)
            val conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.requestMethod = "POST"
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            conn.doOutput = true
            conn.connectTimeout = 10000
            conn.readTimeout = 10000

            val json = JSONObject().apply {
                put("action", "learn_outbound")
                put("topic", "GENERAL")
                put("question", questionRef)
                put("reply_text", replyText)
            }

            OutputStreamWriter(conn.outputStream, "UTF-8").use { writer ->
                writer.write(json.toString())
                writer.flush()
            }

            val code = conn.responseCode
            conn.disconnect()

            if (code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_MOVED_PERM ||
                code == 303
            ) {
                // Google Apps Script responde con 302 después de ejecutar doPost
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun enviarPausaHumano(urlStr: String, phoneDigits: String) {
        try {
            val url = URL(urlStr)
            val conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.requestMethod = "POST"
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            conn.doOutput = true
            conn.connectTimeout = 10000
            conn.readTimeout = 10000

            val json = JSONObject().apply {
                put("action", "human_reply")
                put("phone", phoneDigits)
            }

            OutputStreamWriter(conn.outputStream, "UTF-8").use { writer ->
                writer.write(json.toString())
                writer.flush()
            }

            val code = conn.responseCode
            conn.disconnect()

            if (code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_MOVED_PERM ||
                code == 303
            ) {
                // Google Apps Script responde con 302 después de ejecutar doPost
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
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

        val responseCode = conn.responseCode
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
        val reply = respJson.optString("reply", "")
        return if (reply.isNotBlank()) reply else respJson.optString("respuesta", "")
    }
}
