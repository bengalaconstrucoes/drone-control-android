package com.hy.dronecontrol

import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView

class MainActivity : AppCompatActivity(), SurfaceHolder.Callback {
    private val link = DroneLink()
    private lateinit var tvStatus: TextView
    private lateinit var map: MapView
    private lateinit var videoView: SurfaceView
    private lateinit var edAlt: EditText
    private lateinit var edOverlap: EditText
    private lateinit var edSpeed: EditText
    private var videoDecoder: VideoDecoder? = null
    private var droneMarker: org.osmdroid.views.overlay.Marker? = null
    private val polyPoints = mutableListOf<GeoPoint>()
    private var polyOverlay: org.osmdroid.views.overlay.Polygon? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Configuration.getInstance().load(applicationContext, getSharedPreferences("osmdroid", MODE_PRIVATE))
        setContentView(R.layout.activity_main)
        tvStatus = findViewById(R.id.status)
        map = findViewById(R.id.map)
        videoView = findViewById(R.id.video)
        edAlt = findViewById(R.id.edAlt)
        edOverlap = findViewById(R.id.edOverlap)
        edSpeed = findViewById(R.id.edSpeed)
        videoView.holder.addCallback(this)
        map.setTileSource(TileSourceFactory.MAPNIK)
        map.setMultiTouchControls(true)
        val center = GeoPoint(-8.05, -34.90)
        map.controller.setZoom(15.0)
        map.controller.setCenter(center)
        val receiver = object : org.osmdroid.events.MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                polyPoints.add(p)
                updatePoly()
                tvStatus.text = "Area: ${polyPoints.size} pontos"
                return true
            }
            override fun longPressHelper(p: GeoPoint): Boolean = false
        }
        map.overlays.add(org.osmdroid.views.overlay.MapEventsOverlay(receiver))
        link.onPacket = { data ->
            if (data.size >= 8) {
                try {
                    val lat = (data[0].toInt() and 0xFF or ((data[1].toInt() and 0xFF) shl 8) or ((data[2].toInt() and 0xFF) shl 16) or ((data[3].toInt() and 0xFF) shl 24)).toDouble() / 1e7
                    val lon = (data[4].toInt() and 0xFF or ((data[5].toInt() and 0xFF) shl 8) or ((data[6].toInt() and 0xFF) shl 16) or ((data[7].toInt() and 0xFF) shl 24)).toDouble() / 1e7
                    if (lat in -90.0..90.0 && lon in -180.0..180.0 && (lat != 0.0 || lon != 0.0)) {
                        runOnUiThread {
                            if (droneMarker == null) {
                                droneMarker = org.osmdroid.views.overlay.Marker(map)
                                droneMarker?.setAnchor(org.osmdroid.views.overlay.Marker.ANCHOR_CENTER, org.osmdroid.views.overlay.Marker.ANCHOR_BOTTOM)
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
        findViewById<Button>(R.id.btnAuto).setOnClickListener {
            edAlt.setText("100")
            edOverlap.setText("75")
            edSpeed.setText("5")
            tvStatus.text = "Auto: 100m, 75%, 5m/s"
        }
        findViewById<Button>(R.id.btnMission).setOnClickListener {
            Thread {
                runOnUiThread { tvStatus.text = "Gerando missao..." }
                val poly = polyPoints.map { Pair(it.latitude, it.longitude) }
                if (poly.size < 3) {
                    runOnUiThread { tvStatus.text = "Desenhe area (>=3 pts)" }
                    return@Thread
                }
                val alt = edAlt.text.toString().toDoubleOrNull() ?: 100.0
                val ov = (edOverlap.text.toString().toDoubleOrNull() ?: 75.0) / 100.0
                val spd = edSpeed.text.toString().toDoubleOrNull() ?: 5.0
                val pts = MissionPlanner.plan(poly, alt, MissionPlanner.CAM_1080P, ov, 0.70, spd)
                runOnUiThread { tvStatus.text = "Enviando ${pts.size} pontos..." }
                link.sendWaypoints(pts, alt.toInt(), spd, true)
                runOnUiThread { tvStatus.text = "Missao enviada (${pts.size} pts)" }
            }.start()
        }
        findViewById<Button>(R.id.btnPhoto).setOnClickListener {
            link.sendPhoto()
            tvStatus.text = "Foto pedida"
        }
        findViewById<Button>(R.id.btnClosePoly).setOnClickListener {
            if (polyPoints.size >= 3 && polyPoints.first() != polyPoints.last()) {
                polyPoints.add(polyPoints.first())
                updatePoly()
                tvStatus.text = "Poligono fechado (${polyPoints.size} pts)"
            }
        }
        findViewById<Button>(R.id.btnClear).setOnClickListener {
            polyPoints.clear()
            if (polyOverlay != null) map.overlays.remove(polyOverlay)
            polyOverlay = null
            map.invalidate()
            tvStatus.text = "Area limpa"
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        videoDecoder = VideoDecoder(holder.surface)
        videoDecoder?.start()
    }
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
    override fun surfaceDestroyed(holder: SurfaceHolder) { videoDecoder?.stop() }

    override fun onDestroy() {
        super.onDestroy()
        link.close()
        videoDecoder?.stop()
    }

    private fun updatePoly() {
        if (polyOverlay != null) map.overlays.remove(polyOverlay)
        if (polyPoints.size >= 2) {
            polyOverlay = org.osmdroid.views.overlay.Polygon(map)
            polyOverlay?.points = ArrayList(polyPoints)
            polyOverlay?.fillColor = android.graphics.Color.argb(40, 0, 0, 255)
            polyOverlay?.strokeColor = android.graphics.Color.BLUE
            map.overlays.add(polyOverlay)
        }
        map.invalidate()
    }

    override fun onResume() { super.onResume(); map.onResume() }
    override fun onPause() { super.onPause(); map.onPause() }
}
