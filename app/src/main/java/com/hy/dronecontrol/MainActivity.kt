package com.hy.dronecontrol

import android.content.Context
import android.graphics.Color
import android.os.Environment
import androidx.exifinterface.media.ExifInterface
import java.io.File
import android.net.ConnectivityManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import java.io.File
import java.util.Locale

class MainActivity : AppCompatActivity(), SurfaceHolder.Callback {
    private val link = DroneLink()
    private lateinit var tvStatus: TextView
    private lateinit var map: MapView
    private lateinit var videoView: SurfaceView
    private lateinit var edAlt: EditText
    private lateinit var edOverlap: EditText
    private lateinit var edSpeed: EditText
    private lateinit var spCam: Spinner

    @Volatile
    private var videoDecoder: VideoDecoder? = null
    @Volatile
    private var videoWanted = false
    @Volatile
    private var surface: Surface? = null

    private var droneMarker: Marker? = null
    private val polyPoints = mutableListOf<GeoPoint>()
    private var polyOverlay: Polygon? = null
    private var polyClosed = false
    private val routeOverlays = mutableListOf<Polyline>()
    private var lastMission: MissionPlanner.Mission? = null
    @Volatile
    private var lastMsg = "Toque Conectar"
    @Volatile
    private var destroyed = false
    @Volatile
    private var generatingMission = false
    @Volatile
    private var sendingMission = false
    @Volatile
    private var lastGps: Pair<Double, Double>? = null
    @Volatile
    private var lastGpsMs = 0L
    @Volatile
    private var lastDownloadedPhoto: String? = null
    @Volatile
    private var lastWifiCheckMs = 0L
    @Volatile
    private var lastWifiOk = false
    private val telemetry = DroneProtocol.Telemetry()

    private data class Snapshot(
        val lat: Double,
        val lon: Double,
        val alt: Double?,
        val yaw: Double?,
        val volt: Double?,
        val sat: Int?
    )

    private val handler = Handler(Looper.getMainLooper())
    private val statusTick = object : Runnable {
        override fun run() {
            refreshStatus()
            handler.postDelayed(this, 2000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Logger.init(applicationContext)
        Logger.log("APP", "onCreate")
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Configuration.getInstance().load(applicationContext, getSharedPreferences("osmdroid", MODE_PRIVATE))
        setContentView(R.layout.activity_main)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            val perms = arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION)
            if (perms.any { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }) {
                requestPermissions(perms, 1001)
            }
        }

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
        map.controller.setZoom(15.0)
        map.controller.setCenter(GeoPoint(-8.05, -34.90))

        val receiver = object : org.osmdroid.events.MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                if (polyClosed) {
                    lastMsg = "Area fechada. Use Desfazer ou Limpar."
                    refreshStatus()
                    return true
                }
                polyPoints.add(p)
                clearRoute()
                updatePoly()
                lastMsg = "Area: ${polyPoints.size} pontos"
                refreshStatus()
                return true
            }

            override fun longPressHelper(p: GeoPoint): Boolean = false
        }
        map.overlays.add(MapEventsOverlay(receiver))

        link.onPacket = packet@ { data ->
            if (destroyed) return@packet
            val gps = synchronized(telemetry) {
                val updated = DroneProtocol.applyPacket(data, telemetry)
                val lat = telemetry.lat
                val lon = telemetry.lon
                if (!updated || lat == null || lon == null) null
                else Snapshot(lat, lon, telemetry.altM, telemetry.yawDeg, telemetry.voltage, telemetry.satellites)
            }
            if (gps != null) {
                val now = System.currentTimeMillis()
                val prev = lastGps
                // Ignora salto de GPS maior que 150 m em menos de 5 s (pacote corrompido).
                val jump = prev != null && now - lastGpsMs < 5000 &&
                    distanceM(prev.first, prev.second, gps.lat, gps.lon) > 150.0
                if (!jump) {
                    lastGps = Pair(gps.lat, gps.lon)
                    lastGpsMs = now
                    Logger.flight(gps.lat, gps.lon, gps.alt, gps.yaw, gps.volt, gps.sat)
                    runOnUiThread {
                        if (isDestroyed) return@runOnUiThread
                        if (droneMarker == null) {
                            droneMarker = Marker(map)
                            droneMarker?.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                            droneMarker?.title = "Drone"
                            map.overlays.add(droneMarker)
                        }
                        droneMarker?.position = GeoPoint(gps.lat, gps.lon)
                        map.invalidate()
                        refreshStatus()
                    }
                }
            }
        }
        link.onStatus = status@ { s ->
            if (destroyed) return@status
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                lastMsg = s
                refreshStatus()
            }
        }
        link.onProgress = progress@ { sent, total ->
            if (destroyed) return@progress
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                lastMsg = "Enviando $sent/$total"
                refreshStatus()
            }
        }

        findViewById<Button>(R.id.btnConnect).setOnClickListener {
            if (link.isOpen) {
                lastMsg = "Ja conectado"
            } else {
                link.open()
                if (link.isOpen) Logger.startFlight()
            }
            refreshStatus()
        }
        findViewById<Button>(R.id.btnAuto).setOnClickListener {
            edAlt.setText("100")
            edOverlap.setText("75")
            edSpeed.setText("5")
            spCam.setSelection(0)
            lastMsg = "Auto: 100m, 75%, 5m/s, 1080p"
            refreshStatus()
        }
        findViewById<Button>(R.id.btnMission).setOnClickListener {
            if (generatingMission) {
                lastMsg = "Gerando missao..."
                refreshStatus()
                return@setOnClickListener
            }
            if (polyPoints.size < 3) {
                lastMsg = "Desenhe a area (min. 3 pontos)"
                refreshStatus()
                return@setOnClickListener
            }
            generateMission()
        }
        findViewById<Button>(R.id.btnPhoto).setOnClickListener {
            if (!link.isOpen) {
                lastMsg = "Toque Conectar antes de pedir foto"
                refreshStatus()
                return@setOnClickListener
            }
            link.sendPhoto()
            val gpsAtShot = lastGps
            val altAtShot = telemetry.altM
            val yawAtShot = telemetry.yawDeg
            val speedHAtShot = telemetry.speedH
            val voltAtShot = telemetry.voltage
            val satAtShot = telemetry.satellites
            val distAtShot = telemetry.distanceM
            lastMsg = "Foto pedida"
            refreshStatus()
            Thread {
                Thread.sleep(4000)
                if (isDestroyed) return@Thread
                val base = getExternalFilesDir(Environment.DIRECTORY_PICTURES)
                val dir = File(base ?: cacheDir, "DroneControl").apply { mkdirs() }
                var file: File? = null
                for (remote in listOf("/tmp/photo/", "/mnt/photo/")) {
                    file = PhotoDownloader.downloadLatest(remote, dir, lastDownloadedPhoto)
                    if (file != null) break
                }
                if (file != null) {
                    lastDownloadedPhoto = file.name
                    try {
                        val exif = ExifInterface(file.absolutePath)
                        if (gpsAtShot != null) exif.setLatLong(gpsAtShot.first, gpsAtShot.second)
                        if (altAtShot != null) {
                            exif.setAttribute(ExifInterface.TAG_GPS_ALTITUDE, "${altAtShot}/1")
                            exif.setAttribute(ExifInterface.TAG_GPS_ALTITUDE_REF, if (altAtShot >= 0) "0" else "1")
                        }
                        if (yawAtShot != null) {
                            exif.setAttribute(ExifInterface.TAG_GPS_TRACK, "${yawAtShot}/1")
                            exif.setAttribute(ExifInterface.TAG_GPS_TRACK_REF, "T")
                        }
                        if (speedHAtShot != null) {
                            exif.setAttribute(ExifInterface.TAG_GPS_SPEED, "${(speedHAtShot * 3.6)}/1")
                            exif.setAttribute(ExifInterface.TAG_GPS_SPEED_REF, "K")
                        }
                        val now = java.text.SimpleDateFormat("yyyy:MM:dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())
                        exif.setAttribute(ExifInterface.TAG_DATETIME, now)
                        exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, now)
                        val desc = buildString {
                            append("Drone HfunPro")
                            if (voltAtShot != null) append(" | V=${String.format(java.util.Locale.US, "%.1f", voltAtShot)}")
                            if (satAtShot != null) append(" | sat=$satAtShot")
                            if (distAtShot != null) append(" | dist=${distAtShot}m")
                        }
                        exif.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, desc)
                        exif.saveAttributes()
                    } catch (e: Exception) {
                        Logger.log("PHOTO", "geotag err: $e")
                    }
                    runOnUiThread {
                        if (!isDestroyed) {
                            lastMsg = "Foto salva: ${file.name}"
                            refreshStatus()
                        }
                    }
                } else {
                    runOnUiThread {
                        if (!isDestroyed) {
                            lastMsg = "Foto pedida (sem download)"
                            refreshStatus()
                        }
                    }
                }
            }.start()
        }
        findViewById<Button>(R.id.btnVidStart).setOnClickListener {
            if (!link.isOpen) {
                lastMsg = "Toque Conectar antes de ligar o video"
                refreshStatus()
                return@setOnClickListener
            }
            link.startVideo()
            videoWanted = true
            lastMsg = "Video ligado"
            refreshStatus()
            Thread {
                try {
                    Thread.sleep(1200)
                } catch (_: InterruptedException) {
                }
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    if (videoWanted) {
                        val s = surface
                        if (s != null && videoDecoder == null) {
                            videoDecoder = VideoDecoder(s)
                            videoDecoder?.start()
                        }
                    }
                }
            }.start()
        }
        findViewById<Button>(R.id.btnVidStop).setOnClickListener {
            videoWanted = false
            videoDecoder?.stop()
            videoDecoder = null
            link.stopVideo()
            lastMsg = "Video desligado"
            refreshStatus()
        }
        findViewById<Button>(R.id.btnClosePoly).setOnClickListener {
            if (polyPoints.size < 3) {
                lastMsg = "Coloque pelo menos 3 pontos"
            } else {
                polyClosed = true
                updatePoly()
                lastMsg = "Poligono fechado (${polyPoints.size} pts)"
            }
            refreshStatus()
        }
        findViewById<Button>(R.id.btnKml).setOnClickListener { exportKml() }
        findViewById<Button>(R.id.btnStop).setOnClickListener {
            videoWanted = false
            videoDecoder?.stop()
            videoDecoder = null
            link.close()
            Logger.stopFlight()
            lastMsg = "Conexao parada"
            refreshStatus()
        }
        findViewById<Button>(R.id.btnRTH).setOnClickListener {
            if (!link.isOpen) {
                lastMsg = "Toque Conectar antes de acionar RTH"
                refreshStatus()
                return@setOnClickListener
            }
            link.sendRTH()
            lastMsg = "RTH acionado"
            refreshStatus()
        }
        findViewById<Button>(R.id.btnClear).setOnClickListener {
            polyPoints.clear()
            polyClosed = false
            clearRoute()
            updatePoly()
            lastMsg = "Area limpa"
            refreshStatus()
        }
        findViewById<Button>(R.id.btnUndo).setOnClickListener {
            if (polyPoints.isNotEmpty()) {
                polyPoints.removeAt(polyPoints.size - 1)
                polyClosed = false
                clearRoute()
                updatePoly()
                lastMsg = "Area: ${polyPoints.size} pontos"
            }
            refreshStatus()
        }
        findViewById<Button>(R.id.btnCenter).setOnClickListener {
            val gps = lastGps
            if (gps != null) {
                map.controller.setZoom(18.0)
                map.controller.setCenter(GeoPoint(gps.first, gps.second))
            } else if (polyPoints.isNotEmpty()) {
                zoomToPoints(polyPoints)
            } else {
                lastMsg = "Sem GPS do drone"
            }
            refreshStatus()
        }
    }

    private fun generateMission() {
        val alt = edAlt.text.toString().toDoubleOrNull()
        val ovPct = edOverlap.text.toString().toDoubleOrNull()
        val spd = edSpeed.text.toString().toDoubleOrNull()
        if (alt == null || alt !in 1.0..500.0) {
            lastMsg = "Altitude invalida (1 a 500 m)"
            refreshStatus()
            return
        }
        if (ovPct == null || ovPct !in 0.0..95.0) {
            lastMsg = "Sobreposicao invalida (0 a 95%)"
            refreshStatus()
            return
        }
        if (spd == null || spd <= 0.0) {
            lastMsg = "Velocidade invalida"
            refreshStatus()
            return
        }
        if (generatingMission) {
            lastMsg = "Gerando missao..."
            refreshStatus()
            return
        }
        generatingMission = true
        val cam = when (spCam.selectedItemPosition) {
            1 -> MissionPlanner.CAM_2K
            2 -> MissionPlanner.CAM_4K
            else -> MissionPlanner.CAM_1080P
        }
        val polySnapshot = ArrayList(polyPoints)
        val poly = polySnapshot.map { Pair(it.latitude, it.longitude) }
        lastMsg = "Gerando missao..."
        refreshStatus()
        Thread {
            try {
                val m = MissionPlanner.plan(poly, alt, cam, ovPct / 100.0, ovPct / 100.0, spd)
                runOnUiThread { showMission(m) }
            } catch (e: Exception) {
                runOnUiThread {
                    lastMsg = "Erro: ${e.message}"
                    refreshStatus()
                }
            } finally {
                runOnUiThread { generatingMission = false }
            }
        }.start()
    }

    private fun showMission(m: MissionPlanner.Mission) {
        clearRoute()
        lastMission = m
        for (l in m.lines) {
            val route = Polyline(map)
            route.setPoints(listOf(GeoPoint(l.lat1, l.lon1), GeoPoint(l.lat2, l.lon2)))
            route.outlinePaint.color = Color.rgb(0, 140, 255)
            route.outlinePaint.strokeWidth = 4f
            map.overlays.add(route)
            routeOverlays.add(route)
        }
        val all = polyPoints + m.waypoints.map { GeoPoint(it.lat, it.lon) }
        zoomToPoints(all)
        map.invalidate()

        val summary = String.format(
            Locale.US, "%d fotos, %.0f m, ~%.0f min, GSD %.1f cm",
            m.photos, m.distance, m.timeS / 60.0, m.gsdCm
        )
        lastMsg = "Missao: $summary"
        refreshStatus()
        AlertDialog.Builder(this)
            .setTitle("Enviar missao?")
            .setMessage("$summary\n\nAltura: ${edAlt.text} m\nPontos: ${m.waypoints.size}\n\nEnviar para o drone agora?")
            .setPositiveButton("Enviar") { _, _ -> sendMission(m) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun sendMission(m: MissionPlanner.Mission) {
        if (sendingMission) {
            lastMsg = "Enviando missao..."
            refreshStatus()
            return
        }
        if (!link.isOpen) {
            lastMsg = "Toque Conectar antes de enviar"
            refreshStatus()
            return
        }
        sendingMission = true
        Thread {
            if (isDestroyed) return@Thread
            val n = link.sendWaypoints(m.waypoints)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                lastMsg = if (n == m.waypoints.size) "Missao enviada (${n} pts)"
                else "Envio interrompido ($n/${m.waypoints.size})"
                sendingMission = false
                refreshStatus()
            }
        }.start()
    }

    private fun clearRoute() {
        for (r in routeOverlays) map.overlays.remove(r)
        routeOverlays.clear()
        lastMission = null
        map.invalidate()
    }

    private fun zoomToPoints(points: List<GeoPoint>) {
        if (points.isEmpty()) return
        try {
            map.zoomToBoundingBox(BoundingBox.fromGeoPoints(points), true, 80)
        } catch (_: Exception) {
        }
    }

    private fun exportKml() {
        val m = lastMission
        if (m == null) {
            lastMsg = "Gere a missao primeiro"
            refreshStatus()
            return
        }
        try {
            val dir = getExternalFilesDir(null) ?: filesDir
            val f = File(dir, "missao.kml")
            val alt = m.waypoints.firstOrNull()?.alt ?: (edAlt.text.toString().toDoubleOrNull() ?: 100.0)
            val sb = StringBuilder()
            sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            sb.append("<kml xmlns=\"http://www.opengis.net/kml/2.2\"><Document><name>Missao drone</name>")
            sb.append("<Style id=\"line\"><LineStyle><color>ff0000ff</color><width>2</width></LineStyle></Style>")
            for (l in m.lines) {
                sb.append("<Placemark><styleUrl>#line</styleUrl><LineString><tessellate>1</tessellate><coordinates>")
                sb.append(String.format(Locale.US, "%.7f,%.7f,%.0f %.7f,%.7f,%.0f", l.lon1, l.lat1, alt, l.lon2, l.lat2, alt))
                sb.append("</coordinates></LineString></Placemark>")
            }
            for ((i, w) in m.waypoints.withIndex()) {
                sb.append(String.format(Locale.US, "<Placemark><name>P%d</name><Point><coordinates>%.7f,%.7f,%.0f</coordinates></Point></Placemark>", i, w.lon, w.lat, w.alt))
            }
            sb.append("</Document></kml>")
            f.writeText(sb.toString())
            lastMsg = "KML salvo: ${f.absolutePath}"
        } catch (e: Exception) {
            lastMsg = "Erro KML: $e"
        }
        refreshStatus()
    }

    private fun droneWifi(): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastWifiCheckMs < 2000) return lastWifiOk
        lastWifiCheckMs = now
        val ok = try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val networks = cm.allNetworks
            var found = false
            for (n in networks) {
                val lp = cm.getLinkProperties(n) ?: continue
                val addr = lp.linkAddresses.any { it.address.hostAddress?.startsWith("192.168.100.") == true }
                val gw = lp.routes.any { it.gateway?.hostAddress == DroneProtocol.DRONE_IP }
                if (addr || gw) { found = true; break }
            }
            found
        } catch (_: Exception) {
            false
        }
        lastWifiOk = ok
        return ok
    }

    private fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
            Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) *
            Math.sin(dLon / 2) * Math.sin(dLon / 2)
        return 2 * r * Math.asin(Math.sqrt(a))
    }

    private fun refreshStatus() {
        val wifi = if (droneWifi()) "WiFi drone OK" else "WiFi drone: sem conexao"
        val gps = lastGps?.let { String.format(Locale.US, "Drone %.6f, %.6f", it.first, it.second) }
            ?: "GPS drone: sem fix"
        val t = synchronized(telemetry) {
            String.format(
                Locale.US, "Alt %s | Rumo %s | Bat %s | Sat %s",
                telemetry.altM?.let { String.format(Locale.US, "%.0fm", it) } ?: "-",
                telemetry.yawDeg?.let { String.format(Locale.US, "%.0f", it) } ?: "-",
                telemetry.voltage?.let { String.format(Locale.US, "%.1fV", it) } ?: "-",
                telemetry.satellites?.toString() ?: "-"
            )
        }
        tvStatus.text = "$wifi | $gps\n$t | $lastMsg"
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        val s = holder.surface ?: return
        surface = s
        if (videoWanted && videoDecoder == null) {
            videoDecoder = VideoDecoder(s)
            videoDecoder?.start()
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surface = null
        videoDecoder?.stop()
        videoDecoder = null
    }

    override fun onResume() {
        super.onResume()
        map.onResume()
        refreshStatus()
        handler.post(statusTick)
        if (videoWanted && surface != null && videoDecoder == null) {
            videoDecoder = VideoDecoder(surface!!)
            videoDecoder?.start()
        }
    }

    override fun onPause() {
        handler.removeCallbacks(statusTick)
        map.onPause()
        videoDecoder?.stop()
        videoDecoder = null
        super.onPause()
    }

    override fun onDestroy() {
        destroyed = true
        handler.removeCallbacks(statusTick)
        link.onPacket = null
        link.onStatus = null
        link.onProgress = null
        videoWanted = false
        videoDecoder?.stop()
        videoDecoder = null
        link.close()
        Logger.stopFlight()
        super.onDestroy()
    }

    private fun updatePoly() {
        polyOverlay?.let { map.overlays.remove(it) }
        polyOverlay = null
        if (polyPoints.isNotEmpty()) {
            val p = Polygon(map)
            p.points = ArrayList(polyPoints)
            p.fillPaint.color = Color.argb(40, 0, 0, 255)
            p.outlinePaint.color = Color.BLUE
            p.outlinePaint.strokeWidth = 4f
            map.overlays.add(p)
            polyOverlay = p
        }
        map.invalidate()
    }
}
