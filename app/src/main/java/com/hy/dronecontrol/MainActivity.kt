package com.hy.dronecontrol

import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    private val link = DroneLink()
    private lateinit var tvStatus: TextView
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tvStatus = TextView(this)
        tvStatus.text = "DroneControl"
        link.onPacket = { data ->
            runOnUiThread { tvStatus.text = "RX ${data.size} bytes: ${data.take(16).joinToString(" ") { "%02x".format(it) }}" }
        }
        val btnConnect = Button(this)
        btnConnect.text = "Conectar"
        btnConnect.setOnClickListener {
            link.open()
            tvStatus.text = "Conectado (UDP)"
        }
        val btnMission = Button(this)
        btnMission.text = "Enviar missao (teste)"
        btnMission.setOnClickListener {
            Thread {
                runOnUiThread { tvStatus.text = "Enviando missao..." }
                val pts = listOf(
                    Pair(-8.05, -34.90), Pair(-8.05, -34.89),
                    Pair(-8.06, -34.89), Pair(-8.06, -34.90)
                )
                link.sendWaypoints(pts, 100, 5.0)
                runOnUiThread { tvStatus.text = "Missao enviada (${pts.size} pts)" }
            }.start()
        }
        val btnPhoto = Button(this)
        btnPhoto.text = "Foto"
        btnPhoto.setOnClickListener {
            link.sendPhoto()
            tvStatus.text = "Foto pedida"
        }
        val layout = LinearLayout(this)
        layout.orientation = LinearLayout.VERTICAL
        layout.addView(tvStatus)
        layout.addView(btnConnect)
        layout.addView(btnMission)
        layout.addView(btnPhoto)
        setContentView(layout)
    }
}
