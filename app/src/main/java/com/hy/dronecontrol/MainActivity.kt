package com.hy.dronecontrol

import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView

class MainActivity : AppCompatActivity() {
    private val link = DroneLink()
    private lateinit var tvStatus: TextView
    private lateinit var map: MapView
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Configuration.getInstance().load(applicationContext, getSharedPreferences("osmdroid", MODE_PRIVATE))
        setContentView(R.layout.activity_main)
        tvStatus = findViewById(R.id.status)
        map = findViewById(R.id.map)
        map.setTileSource(TileSourceFactory.MAPNIK)
        map.setMultiTouchControls(true)
        val center = GeoPoint(-8.05, -34.90)
        map.controller.setZoom(15.0)
        map.controller.setCenter(center)
        link.onPacket = { data ->
            runOnUiThread { tvStatus.text = "RX ${data.size} bytes" }
        }
        findViewById<Button>(R.id.btnConnect).setOnClickListener {
            link.open()
            tvStatus.text = "Conectado (UDP)"
        }
        findViewById<Button>(R.id.btnMission).setOnClickListener {
            Thread {
                runOnUiThread { tvStatus.text = "Gerando missao..." }
                val poly = listOf(
                    Pair(-8.05, -34.90), Pair(-8.05, -34.89),
                    Pair(-8.06, -34.89), Pair(-8.06, -34.90)
                )
                val pts = MissionPlanner.plan(poly, 100.0, MissionPlanner.CAM_1080P, 0.75, 0.70, 5.0)
                runOnUiThread { tvStatus.text = "Enviando ${pts.size} pontos..." }
                link.sendWaypoints(pts, 100, 5.0)
                runOnUiThread { tvStatus.text = "Missao enviada (${pts.size} pts)" }
            }.start()
        }
        findViewById<Button>(R.id.btnPhoto).setOnClickListener {
            link.sendPhoto()
            tvStatus.text = "Foto pedida"
        }
    }

    override fun onResume() { super.onResume(); map.onResume() }
    override fun onPause() { super.onPause(); map.onPause() }
}
