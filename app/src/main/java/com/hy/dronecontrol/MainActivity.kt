package com.hy.dronecontrol

import android.graphics.Color
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon

class MainActivity : AppCompatActivity() {
    private val link = DroneLink()
    private lateinit var tvStatus: TextView
    private lateinit var map: MapView
    private var droneMarker: Marker? = null
    private val polyPoints = mutableListOf<GeoPoint>()
    private var polyOverlay: Polygon? = null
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
        val receiver = object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                polyPoints.add(p)
                updatePoly()
                tvStatus.text = "Area: ${polyPoints.size} pontos"
                return true
            }
            override fun longPressHelper(p: GeoPoint): Boolean = false
        }
        map.overlays.add(MapEventsOverlay(receiver))
        link.onPacket = { data ->
            if (data.size >= 8) {
                try {
                    val lat = (data[0].toInt() and 0xFF or ((data[1].toInt() and 0xFF) shl 8) or ((data[2].toInt() and 0xFF) shl 16) or ((data[3].toInt() and 0xFF) shl 24)).toDouble() / 1e7
                    val lon = (data[4].toInt() and 0xFF or ((data[5].toInt() and 0xFF) shl 8) or ((data[6].toInt() and 0xFF) shl 16) or ((data[7].toInt() and 0xFF) shl 24)).toDouble() / 1e7
                    if (lat in -90.0..90.0 && lon in -180.0..180.0 && (lat != 0.0 || lon != 0.0)) {
                        runOnUiThread {
                            if (droneMarker == null) {
                                droneMarker = Marker(map)
                                droneMarker?.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                                droneMarker?.title = "Drone"
                                map.overlays.add(droneMarker)
                            }
                            droneMarker?.position = GeoPoint(lat, lon)
                            map.invalidate()
                            tvStatus.text = "Drone: %.6f, %.6f".format(lat, lon)
                        }
                    }
                } catch (e: Exception) { }
            }
        }
        findViewById<Button>(R.id.btnConnect).setOnClickListener {
            link.open()
            tvStatus.text = "Conectado (UDP)"
        }
        findViewById<Button>(R.id.btnMission).setOnClickListener {
            Thread {
                runOnUiThread { tvStatus.text = "Gerando missao..." }
                val poly = polyPoints.map { Pair(it.latitude, it.longitude) }
                if (poly.size < 3) {
                    runOnUiThread { tvStatus.text = "Desenhe area (>=3 pts)" }
                    return@Thread
                }
                val pts = MissionPlanner.plan(poly, 100.0, MissionPlanner.CAM_1080P, 0.75, 0.70, 5.0)
                runOnUiThread { tvStatus.text = "Enviando ${pts.size} pontos..." }
                link.sendWaypoints(pts, 100, 5.0, true)
                runOnUiThread { tvStatus.text = "Missao enviada (${pts.size} pts)" }
            }.start()
        }
        findViewById<Button>(R.id.btnPhoto).setOnClickListener {
            link.sendPhoto()
            tvStatus.text = "Foto pedida"
        }
        findViewById<Button>(R.id.btnClear).setOnClickListener {
            polyPoints.clear()
            if (polyOverlay != null) map.overlays.remove(polyOverlay)
            polyOverlay = null
            map.invalidate()
            tvStatus.text = "Area limpa"
        }
    }

    private fun updatePoly() {
        if (polyOverlay != null) map.overlays.remove(polyOverlay)
        if (polyPoints.size >= 2) {
            polyOverlay = Polygon(map)
            polyOverlay?.points = ArrayList(polyPoints)
            polyOverlay?.fillColor = Color.argb(40, 0, 0, 255)
            polyOverlay?.strokeColor = Color.BLUE
            map.overlays.add(polyOverlay)
        }
        map.invalidate()
    }

    override fun onResume() { super.onResume(); map.onResume() }
    override fun onPause() { super.onPause(); map.onPause() }
}
