package com.hy.dronecontrol

import android.os.Bundle
import android.os.Environment
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import java.io.File

class MainActivity : AppCompatActivity(), SurfaceHolder.Callback {
    private val link = DroneLink()
    private lateinit var tvStatus: TextView
    private lateinit var map: MapView
    private lateinit var videoView: SurfaceView
    private lateinit var edAlt: EditText
    private lateinit var edOverlap: EditText
    private lateinit var edSpeed: EditText
    private lateinit var spCam: Spinner
    private var videoDecoder: VideoDecoder? = null
    private var droneMarker: org.osmdroid.views.overlay.Marker? = null
    private val polyPoints = mutableListOf<GeoPoint>()
    private var polyOverlay: org.osmdroid.views.overlay.Polygon? = null
    private var lastMission: List<Pair<Double, Double>> = emptyList()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Logger.init(applicationContext)
        Logger.log("APP", "onCreate")
        Configuration.getInstance().load(applicationContext, getSharedPreferences("osmdroid", MODE_PRIVATE))
        setContentView(R.layout.activity_main)
        tvStatus = findViewById(R.id.status)
        map = findViewById(R.id.map)
        videoView = findViewById(R.id.video)
        edAlt = findViewById(R.id.edAlt)
        edOverlap = findViewById(R.id.edOverlap)
        edSpeed = findViewById(R.id.edSpeed)
        spCam = findViewById(R.id.spCam)
        val cams = arrayOf("1080p", "2K", "4K")
        spCam.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, cams)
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
            Logger.log("GPS", "packet ${data.size} bytes type=${if (data.isNotEmpty()) data[0].toInt() and 0xFF else -1}")
            val gps = decodeGps(data)
            if (gps != null) {
                val (lat, lon) = gps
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
        }
        link.onProgress = { sent, total ->
            runOnUiThread { tvStatus.text = "Enviando $sent/$total" }
        }
        findViewById<Button>(R.id.btnConnect).setOnClickListener {
            link.open()
            tvStatus.text = "Conectado (UDP)"
        }
        findViewById<Button>(R.id.btnAuto).setOnClickListener {
            edAlt.setText("100")
            edOverlap.setText("75")
            edSpeed.setText("5")
            spCam.setSelection(0)
            tvStatus.text = "Auto: 100m, 75%, 5m/s, 1080p"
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
                val cam = when (spCam.selectedItemPosition) { 1 -> MissionPlanner.CAM_2K; 2 -> MissionPlanner.CAM_4K; else -> MissionPlanner.CAM_1080P }
                val pts = MissionPlanner.plan(poly, alt, cam, ov, 0.70, spd)
                lastMission = pts
                runOnUiThread { tvStatus.text = "Enviando ${pts.size} pontos..." }
                link.sendWaypoints(pts, alt.toInt(), spd, true)
                runOnUiThread { tvStatus.text = "Missao enviada (${pts.size} pts)" }
            }.start()
        }
        findViewById<Button>(R.id.btnPhoto).setOnClickListener {
            link.sendPhoto()
            tvStatus.text = "Foto pedida"
        }
        findViewById<Button>(R.id.btnVidStart).setOnClickListener {
            link.startVideo()
            tvStatus.text = "Video iniciado"
        }
        findViewById<Button>(R.id.btnVidStop).setOnClickListener {
            link.stopVideo()
            tvStatus.text = "Video parado"
        }
        findViewById<Button>(R.id.btnClosePoly).setOnClickListener {
            if (polyPoints.size >= 3 && polyPoints.first() != polyPoints.last()) {
                polyPoints.add(polyPoints.first())
                updatePoly()
                tvStatus.text = "Poligono fechado (${polyPoints.size} pts)"
            }
        }
        findViewById<Button>(R.id.btnKml).setOnClickListener {
            if (lastMission.isEmpty()) {
                tvStatus.text = "Gere missao primeiro"
                return@setOnClickListener
            }
            try {
                val dir = getExternalFilesDir(null)
                val f = File(dir, "missao.kml")
                val sb = StringBuilder()
                sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<kml xmlns=\"http://www.opengis.net/kml/2.2\"><Document><name>M</name><Placemark><LineString><coordinates>")
                val alt = edAlt.text.toString().toDoubleOrNull() ?: 100.0
                for (p in lastMission) sb.append("%.7f,%.7f,%.0f ".format(p.second, p.first, alt))
                sb.append("</coordinates></LineString></Placemark></Document></kml>")
                f.writeText(sb.toString())
                tvStatus.text = "KML salvo: ${f.absolutePath}"
            } catch (e: Exception) {
                tvStatus.text = "Erro KML: $e"
            }
        }
        findViewById<Button>(R.id.btnStop).setOnClickListener {
            link.close()
            link.open()
            tvStatus.text = "Conexao reiniciada"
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

    private fun readInt32LE(data: ByteArray, off: Int): Int {
        if (off + 4 > data.size) return 0
        return (data[off].toInt() and 0xFF) or ((data[off+1].toInt() and 0xFF) shl 8) or ((data[off+2].toInt() and 0xFF) shl 16) or ((data[off+3].toInt() and 0xFF) shl 24)
    }

    private fun decodeGps(data: ByteArray): Pair<Double, Double>? {
        // Try type 140 / 157 (GPS packets): lat/lon typically at offset 3 or 4 as int32 x1e7
        if (data.size >= 8) {
            val type = data[0].toInt() and 0xFF
            val candidates = mutableListOf<Pair<Int,Int>>()
            // type 140 (0x8C) and 157 (0x9D) known GPS packets
            if (type == 140 || type == 157) {
                // try several offsets
                for (off in listOf(3, 4, 5, 6, 7, 8)) {
                    if (off + 8 <= data.size) {
                        val lat = readInt32LE(data, off).toDouble() / 1e7
                        val lon = readInt32LE(data, off + 4).toDouble() / 1e7
                        if (lat in -90.0..90.0 && lon in -180.0..180.0 && (lat != 0.0 || lon != 0.0)) {
                            Logger.log("GPS", "decoded type=$type off=$off lat=$lat lon=$lon")
                            return Pair(lat, lon)
                        }
                        // try lon first
                        val lat2 = readInt32LE(data, off + 4).toDouble() / 1e7
                        val lon2 = readInt32LE(data, off).toDouble() / 1e7
                        if (lat2 in -90.0..90.0 && lon2 in -180.0..180.0 && (lat2 != 0.0 || lon2 != 0.0)) {
                            Logger.log("GPS", "decoded type=$type off=$off (swapped) lat=$lat2 lon=$lon2")
                            return Pair(lat2, lon2)
                        }
                    }
                }
            }
            // fallback: original heuristic (first 8 bytes)
            val lat = readInt32LE(data, 0).toDouble() / 1e7
            val lon = readInt32LE(data, 4).toDouble() / 1e7
            if (lat in -90.0..90.0 && lon in -180.0..180.0 && (lat != 0.0 || lon != 0.0)) {
                return Pair(lat, lon)
            }
        }
        return null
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
