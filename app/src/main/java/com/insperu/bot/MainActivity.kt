package com.insperu.bot

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val prefs = getSharedPreferences("insperu_prefs", Context.MODE_PRIVATE)
        val edtUrl = findViewById<EditText>(R.id.edtNexusUrl)
        val btnPermNotif = findViewById<Button>(R.id.btnPermNotif)
        val btnPermFiles = findViewById<Button>(R.id.btnPermFiles)
        val btnIniciar = findViewById<Button>(R.id.btnIniciarBot)
        val txtEstado = findViewById<TextView>(R.id.txtEstado)

        edtUrl.setText(prefs.getString("nexus_url", ""))

        btnPermNotif.setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        btnPermFiles.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                if (!Environment.isExternalStorageManager()) {
                    val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                    intent.data = Uri.parse("package:$packageName")
                    startActivity(intent)
                } else {
                    Toast.makeText(this, "Permiso de archivos ya activo", Toast.LENGTH_SHORT).show()
                }
            }
        }

        btnIniciar.setOnClickListener {
            val url = edtUrl.text.toString().trim()
            if (!url.startsWith("https://script.google.com/")) {
                Toast.makeText(this, "Pega tu URL /exec válida de Google Apps Script", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            prefs.edit().putString("nexus_url", url).apply()

            val serviceIntent = Intent(this, ImageWatcherService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
            txtEstado.text = "Estado: ACTIVO (Vigilando WhatsApp Business 24/7)"
            Toast.makeText(this, "InsperuBot encendido", Toast.LENGTH_SHORT).show()
        }
    }
}
