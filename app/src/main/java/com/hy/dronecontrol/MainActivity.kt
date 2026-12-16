package com.hy.dronecontrol

import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Typeface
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
import android.view.View
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.Toast
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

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
    private var photoPointsOverlay: Overlay? = null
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
    @Volatile
    private var missionActive = false
    private var lowBatteryRthTriggered = false
    // Foto por temporizador manual (independente de missao).
    private var timerPhotoEnabled = false
    private var timerPhotoIntervalMs = 5000L
    private val timerPhotoHandler = Handler(Looper.getMainLooper())
    private val timerPhotoRunnable = object : Runnable {
        override fun run() {
            if (timerPhotoEnabled && link.isOpen) {
                requestPhoto(false)
            }
            if (timerPhotoEnabled) timerPhotoHandler.postDelayed(this, timerPhotoIntervalMs)
        }
    }
    @Volatile
    private var nextPhotoIdx = 0
    @Volatile
    private var nextWpIdx = 0
    @Volatile
    private var remainingPhotosCount = 0
    @Volatile
    private var remainingDistanceM = 0.0
    @Volatile
    private var remainingTimeS = 0.0
    private var flightMode = false
    private var missionSpeed = 5.0
    private var mapMode = 0 // 0 OSM, 1 satelite, 2 OpenAerialMap
    @Volatile
    private var photoInProgress = false
    @Volatile
    private var autoPhotoEnabled = true
    @Volatile
    private var lastAutoPhotoTriggered = -1
    private var homeLat: Double? = null
    private var homeLon: Double? = null

    private val openAerial by lazy {
        object : org.osmdroid.tileprovider.tilesource.XYTileSource(
            "OpenAerial", 0, 19, 256, ".png",
            arrayOf("https://global.imagery.hotosm.org")
        ) {
            override fun getTileURLString(pMapTileIndex: Long): String {
                return String.format(
                    "https://global.imagery.hotosm.org/%d/%d/%d.png",
                    org.osmdroid.util.MapTileIndex.getZoom(pMapTileIndex),
                    org.osmdroid.util.MapTileIndex.getX(pMapTileIndex),
                    org.osmdroid.util.MapTileIndex.getY(pMapTileIndex)
                )
            }
        }
    }

    private val googleSat by lazy {
        object : org.osmdroid.tileprovider.tilesource.XYTileSource(
            "GoogleSat", 0, 19, 256, ".png",
            arrayOf("https://mt1.google.com")
        ) {
            override fun getTileURLString(pMapTileIndex: Long): String {
                return String.format(
                    "https://mt1.google.com/vt/lyrs=s&x=%d&y=%d&z=%d",
                    org.osmdroid.util.MapTileIndex.getX(pMapTileIndex),
                    org.osmdroid.util.MapTileIndex.getY(pMapTileIndex),
                    org.osmdroid.util.MapTileIndex.getZoom(pMapTileIndex)
                )
            }
        }
    }
    private val telemetry = DroneProtocol.Telemetry()

    private data class Snapshot(
        val lat: Double,
        val lon: Double,
        val alt: Double?,
        val yaw: Double?,
        val volt: Double?,
        val sat: Int?,
        val speedH: Double? = null,
        val speedV: Double? = null,
        val roll: Double? = null,
        val pitch: Double? = null,
        val dist: Int? = null
    )

    // Dados congelados no instante do clique em "Foto" para o geotag.
    private data class ShotInfo(
        val lat: Double?,
        val lon: Double?,
        val alt: Double?,
        val yaw: Double?,
        val speedH: Double?,
        val volt: Double?,
        val sat: Int?,
        val dist: Int?,
        val timeMs: Long
    )

    private val handler = Handler(Looper.getMainLooper())
    private val statusTick = object : Runnable {
        override fun run() {
            if (destroyed || isDestroyed) return
            refreshStatus()
            handler.postDelayed(this, 2000)
        }
    }
    private val heartbeatTick = object : Runnable {
        override fun run() {
            if (destroyed || isDestroyed) return
            try {
                Logger.state(heartbeatLine())
            } catch (_: Throwable) {
            }
            handler.postDelayed(this, 30000)
        }
    }

    private fun heartbeatLine(): String {
        val t = synchronized(telemetry) {
            "gps=${lastGps?.let { String.format(Locale.US, "%.6f,%.6f", it.first, it.second) } ?: "-"}" +
                " alt=${telemetry.altM ?: "-"} yaw=${telemetry.yawDeg ?: "-"}" +
                " bat=${telemetry.voltage ?: "-"} sat=${telemetry.satellites ?: "-"}"
        }
        val m = lastMission
        return "link=${link.isOpen} telemetria=${link.hasTelemetry} video=$videoWanted " +
            "missao=$missionActive foto=$nextPhotoIdx/${m?.photoPoints?.size ?: 0} " +
            "wp=$nextWpIdx/${m?.waypoints?.size ?: 0} $t | ${link.statsLine()}"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Logger.init(applicationContext)
        Logger.log("APP", "onCreate")
        if (savedInstanceState != null) Logger.log("APP", "activity recriada (estado salvo)")
        Logger.lastCrash()?.let { crash ->
            lastMsg = "Sessao anterior com erro. Toque Logs."
            Logger.warn("APP", "crash anterior detectado: ${crash.name} (${crash.length()} bytes)")
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        supportActionBar?.hide()
        Configuration.getInstance().load(applicationContext, getSharedPreferences("osmdroid", MODE_PRIVATE))
        setContentView(R.layout.activity_main)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            val perms = arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION)
            if (perms.any { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }) {
                requestPermissions(perms, 1001)
            }
        }

        tvStatus = findViewById(R.id.status)
        tvStatus.setOnLongClickListener {
            showLogsDialog()
            true
        }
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
                Logger.log(
                    "AREA",
                    String.format(
                        Locale.US, "ponto %d: %.7f,%.7f", polyPoints.size, p.latitude, p.longitude
                    )
                )
                refreshStatus()
                return true
            }

            override fun longPressHelper(p: GeoPoint): Boolean = false
        }
        map.overlays.add(MapEventsOverlay(receiver))

        link.onPacket = packet@ { data ->
            if (destroyed) return@packet
            val parsed = DroneProtocol.parse(data)
            link.reportCrcErrors(parsed.crcErrors)
            if (parsed.crcErrors > 0) {
                Logger.logLimited(
                    "crc",
                    "UDP",
                    "checksum invalido (${parsed.crcErrors}) em ${data.size} bytes: ${Logger.hexString(data)}",
                    5000L
                )
            }
            val packets = parsed.packets
            if (packets.isEmpty()) {
                Logger.logLimited(
                    "udp-invalido",
                    "UDP",
                    "datagrama sem pacote valido (${data.size} bytes): ${Logger.hexString(data)}",
                    10000L
                )
                return@packet
            }
            val gps = synchronized(telemetry) {
                var anyGps = false
                for (p in packets) {
                    if (DroneProtocol.applyPacket(p, telemetry)) anyGps = true
                }
                if (!anyGps) null
                else {
                    val lat = telemetry.lat
                    val lon = telemetry.lon
                    if (lat == null || lon == null) null
                    else Snapshot(
                        lat, lon, telemetry.altM, telemetry.yawDeg, telemetry.voltage,
                        telemetry.satellites, telemetry.speedH, telemetry.speedV,
                        telemetry.rollDeg, telemetry.pitchDeg, telemetry.distanceM
                    )
                }
            }
            if (gps != null) {
                val now = System.currentTimeMillis()
                val prev = lastGps
                // Ignora salto de GPS maior que 150 m em menos de 5 s (pacote corrompido).
                val jump = prev != null && now - lastGpsMs < 5000 &&
                    distanceM(prev.first, prev.second, gps.lat, gps.lon) > 150.0
                if (!jump) {
                    if (prev == null) {
                        Logger.log(
                            "GPS",
                            String.format(
                                Locale.US,
                                "primeiro fix %.7f,%.7f alt=%s sat=%s bat=%s",
                                gps.lat, gps.lon, gps.alt, gps.sat, gps.volt
                            )
                        )
                    }
                    lastGps = Pair(gps.lat, gps.lon)
                    lastGpsMs = now
                    Logger.flight(
                        gps.lat, gps.lon, gps.alt, gps.yaw, gps.volt, gps.sat,
                        gps.speedH, gps.speedV, gps.roll, gps.pitch, gps.dist
                    )
                    runOnUiThread {
                        if (destroyed || isDestroyed) return@runOnUiThread
                        if (droneMarker == null) {
                            droneMarker = Marker(map)
                            droneMarker?.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                            droneMarker?.title = "Drone"
                            droneMarker?.icon = resources.getDrawable(android.R.drawable.ic_menu_mylocation, null)
                            map.overlays.add(droneMarker)
                        }
                        droneMarker?.position = GeoPoint(gps.lat, gps.lon)
                        map.invalidate()
                        updateMissionProgress(gps.lat, gps.lon)
                        // RTH automatico em bateria baixa (uma vez por missao).
                        if (missionActive && !lowBatteryRthTriggered) {
                            val v = gps.volt
                            if (v != null && v > 0.0 && v < 6.5) {
                                lowBatteryRthTriggered = true
                                Logger.log("RTH", "bateria baixa (${v}V): RTH automatico")
                                Toast.makeText(this, "Bateria baixa: RTH automatico", Toast.LENGTH_LONG).show()
                                link.sendRTH()
                                missionActive = false
                            }
                        }
                        refreshStatus()
                    }
                } else {
                    Logger.logLimited(
                        "gps-jump",
                        "GPS",
                        String.format(
                            Locale.US,
                            "salto de GPS ignorado (%.0f m em %d ms): %.7f,%.7f -> %.7f,%.7f",
                            prev?.let { distanceM(it.first, it.second, gps.lat, gps.lon) } ?: 0.0,
                            now - lastGpsMs, prev?.first ?: 0.0, prev?.second ?: 0.0, gps.lat, gps.lon
                        ),
                        3000L
                    )
                }
            }
        }
        link.onStatus = status@ { s ->
            if (destroyed) return@status
            runOnUiThread {
                if (destroyed || isDestroyed) return@runOnUiThread
                lastMsg = s
                refreshStatus()
            }
        }
        link.onProgress = progress@ { sent, total ->
            if (destroyed) return@progress
            Logger.logLimited("wp-progresso", "WP", "progresso $sent/$total", 500L)
            runOnUiThread {
                if (destroyed || isDestroyed) return@runOnUiThread
                lastMsg = "Enviando $sent/$total"
                refreshStatus()
            }
        }

        findViewById<Button>(R.id.btnConnect).setOnClickListener {
            Logger.log(
                "UI",
                "Conectar: link=${link.isOpen} telemetria=${link.hasTelemetry} wifi=${droneWifi()}"
            )
            if (link.hasTelemetry) {
                lastMsg = "Ja conectado"
            } else if (link.isOpen) {
                lastMsg = "Aguardando drone..."
            } else {
                link.open()
                if (link.isOpen) {
                    Logger.startFlight()
                    lastMsg = "UDP aberto, aguardando drone"
                }
            }
            refreshStatus()
        }
        findViewById<Button>(R.id.btnAuto).setOnClickListener {
            edAlt.setText("30")
            edOverlap.setText("75")
            edSpeed.setText("5")
            spCam.setSelection(0)
            lastMsg = "Auto: 30m, 75%, 5m/s, 1080p (altitude max. 31m)"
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
            requestPhoto(false)
        }
        findViewById<Button>(R.id.btnPhoto).setOnLongClickListener {
            timerPhotoEnabled = !timerPhotoEnabled
            if (timerPhotoEnabled) {
                Toast.makeText(this, "Foto por timer ligada (${timerPhotoIntervalMs / 1000}s)", Toast.LENGTH_SHORT).show()
                timerPhotoHandler.postDelayed(timerPhotoRunnable, timerPhotoIntervalMs)
            } else {
                timerPhotoHandler.removeCallbacks(timerPhotoRunnable)
                Toast.makeText(this, "Foto por timer desligada", Toast.LENGTH_SHORT).show()
            }
            true
        }
        findViewById<Button>(R.id.btnVidStart).setOnClickListener {
            if (!link.isOpen) {
                lastMsg = "Toque Conectar antes de ligar o video"
                refreshStatus()
                return@setOnClickListener
            }
            link.startVideo()
            videoWanted = true
            applyFlightMode()
            lastMsg = "Video ligado"
            refreshStatus()
            Thread({
                try {
                    Thread.sleep(1200)
                } catch (_: InterruptedException) {
                }
                runOnUiThread {
                    if (destroyed || isDestroyed) return@runOnUiThread
                    if (videoWanted) {
                        val s = surface
                        if (s != null && videoDecoder == null) {
                            videoDecoder = VideoDecoder(s)
                            videoDecoder?.start()
                        }
                    }
                }
            }, "video-start").apply {
                isDaemon = true
                start()
            }
        }
        findViewById<Button>(R.id.btnVidStop).setOnClickListener {
            videoWanted = false
            videoDecoder?.stop()
            videoDecoder = null
            if (link.isOpen) link.stopVideo()
            applyFlightMode()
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
            Logger.log("UI", "Desconectar solicitado: ${link.statsLine()}")
            videoWanted = false
            videoDecoder?.stop()
            videoDecoder = null
            link.close()
            Logger.stopFlight()
            applyFlightMode()
            lastMsg = "Desconectado"
            refreshStatus()
        }
        findViewById<Button>(R.id.btnFlightMode).setOnClickListener {
            flightMode = !flightMode
            Logger.log("UI", "modo voo=$flightMode video=$videoWanted")
            applyFlightMode()
        }

        findViewById<Button>(R.id.btnMapToggle).setOnClickListener {
            mapMode = (mapMode + 1) % 3
            val (src, label) = when (mapMode) {
                1 -> Pair(googleSat, "Satelite")
                2 -> Pair(openAerial, "Aereo")
                else -> Pair(org.osmdroid.tileprovider.tilesource.TileSourceFactory.MAPNIK, "Mapa")
            }
            map.setTileSource(src)
            findViewById<Button>(R.id.btnMapToggle).text = label
            lastMsg = "Mapa: $label"
            Logger.log("UI", "mapa: $label")
            refreshStatus()
        }
        findViewById<Button>(R.id.btnLogs).setOnClickListener { showLogsDialog() }

        findViewById<Button>(R.id.btnRTH).setOnClickListener {
            if (!link.isOpen) {
                lastMsg = "Toque Conectar antes de acionar RTH"
                refreshStatus()
                return@setOnClickListener
            }
            AlertDialog.Builder(this)
                .setTitle("Confirmar RTH")
                .setMessage("O drone voltara para o ponto de decolagem. Continuar?")
                .setPositiveButton("RTH") { _, _ ->
                    Logger.warn("RTH", "RTH confirmado pelo usuario")
                    link.sendRTH()
                    lastMsg = "RTH acionado"
                    refreshStatus()
                }
                .setNegativeButton("Cancelar", null)
                .show()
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
        applyFlightMode()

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

    private fun requestPhoto(auto: Boolean) {
        if (!link.isOpen) {
            if (!auto) {
                lastMsg = "Toque Conectar antes de pedir foto"
                refreshStatus()
            }
            return
        }
        if (photoInProgress) {
            if (!auto) {
                lastMsg = "Foto em andamento..."
                refreshStatus()
            }
            return
        }
        photoInProgress = true
        val shot = captureShot()
        val origin = if (auto) "auto" else "manual"
        Logger.log("PHOTO", "$origin pedido (idx=${if (auto) lastAutoPhotoTriggered else -1}) ${shotDesc(shot)}")
        link.sendPhoto()
        if (!auto) {
            lastMsg = "Foto pedida..."
            refreshStatus()
        }
        Thread({
            try {
                val base = getExternalFilesDir(Environment.DIRECTORY_PICTURES)
                val dir = File(base ?: cacheDir, "DroneControl").apply { mkdirs() }
                val exclude = lastDownloadedPhoto?.let { setOf(it) } ?: emptySet()
                val dl = PhotoDownloader.waitForNewPhoto(
                    remoteDirs = listOf("/tmp/photo/", "/mnt/photo/"),
                    localDir = dir,
                    minTimeMs = shot.timeMs,
                    excludeNames = exclude,
                    timeoutMs = 30000L,
                    pollMs = 1000L
                )
                if (dl != null) {
                    if (!destroyed) lastDownloadedPhoto = dl.remoteName
                    try {
                        geotag(dl.file, shot)
                    } catch (e: Exception) {
                        Logger.error("PHOTO", "geotag err ${dl.file.name}: $e")
                    }
                    Logger.log(
                        "PHOTO",
                        "foto $origin baixada ${dl.file.name} (${dl.file.length()} bytes) ${shotDesc(shot)}"
                    )
                    runOnUiThread {
                        if (!destroyed && !isDestroyed) {
                            lastMsg = if (auto) "Foto auto: ${dl.file.name}" else "Foto salva: ${dl.file.name}"
                            refreshStatus()
                        }
                    }
                } else {
                    Logger.warn("PHOTO", "nenhuma foto nova encontrada via FTP ($origin)")
                    runOnUiThread {
                        if (!destroyed && !isDestroyed) {
                            lastMsg = "Foto pedida (sem foto nova)"
                            refreshStatus()
                        }
                    }
                }
            } catch (e: Exception) {
                Logger.log("PHOTO", "download thread err: $e")
            } finally {
                photoInProgress = false
                // Tenta disparar fotos automaticas pendentes da missao.
                runOnUiThread {
                    if (!destroyed && !isDestroyed && missionActive) {
                        val gps = lastGps
                        if (gps != null) updateMissionProgress(gps.first, gps.second)
                    }
                }
            }
        }, "photo-dl").apply {
            isDaemon = true
            start()
        }
    }

    private fun captureShot(): ShotInfo {
        val gps = lastGps
        synchronized(telemetry) {
            return ShotInfo(
                lat = gps?.first,
                lon = gps?.second,
                alt = telemetry.altM,
                yaw = telemetry.yawDeg,
                speedH = telemetry.speedH,
                volt = telemetry.voltage,
                sat = telemetry.satellites,
                dist = telemetry.distanceM,
                timeMs = System.currentTimeMillis()
            )
        }
    }

    private fun shotDesc(s: ShotInfo): String =
        "lat=${s.lat} lon=${s.lon} alt=${s.alt} yaw=${s.yaw} vel=${s.speedH} " +
            "bat=${s.volt} sat=${s.sat} dist=${s.dist}"

    private fun showLogsDialog() {
        val tv = TextView(this).apply {
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(24, 16, 24, 16)
            text = buildString {
                append("Conexao: ")
                append(
                    if (link.isOpen) {
                        if (link.hasTelemetry) "telemetria OK" else "aguardando drone"
                    } else "desconectada"
                )
                append('\n')
                append(link.statsLine())
                append("\n\n")
                append(Logger.recent(120).joinToString("\n"))
            }
        }
        val scroll = ScrollView(this).apply { addView(tv) }
        AlertDialog.Builder(this)
            .setTitle("Logs / diagnostico")
            .setView(scroll)
            .setPositiveButton("Compartilhar") { _, _ -> shareLogsAsync() }
            .setNeutralButton("Copiar caminho") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("logs", Logger.logDirPath()))
                lastMsg = "Pasta de logs copiada"
                refreshStatus()
            }
            .setNegativeButton("Fechar", null)
            .show()
    }

    /**
     * Gera o ZIP em segundo plano (logs, sessoes, crashes, voos e missoes) e
     * abre o menu de compartilhamento na thread da UI.
     */
    private fun shareLogsAsync() {
        lastMsg = "Gerando pacote de logs..."
        refreshStatus()
        Thread({
            val zip = try {
                Logger.exportBundle()
            } catch (e: Exception) {
                Logger.error("LOG", "export err: $e")
                null
            }
            runOnUiThread {
                if (destroyed || isDestroyed) return@runOnUiThread
                if (zip == null) {
                    lastMsg = "Falha ao gerar o ZIP de logs"
                    refreshStatus()
                    return@runOnUiThread
                }
                try {
                    val uri = FileProvider.getUriForFile(this, packageName + ".fileprovider", zip)
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "application/zip"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, "Logs DroneControl")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(send, "Compartilhar logs"))
                    lastMsg = "Logs prontos: ${zip.name}"
                } catch (e: Exception) {
                    Logger.error("LOG", "share err: $e")
                    lastMsg = "Falha ao compartilhar: ${e.message}"
                }
                refreshStatus()
            }
        }, "log-export").apply {
            isDaemon = true
            start()
        }
    }

    /** Avisos de pre-voo mostrados antes de enviar a missao (nao bloqueiam). */
    private fun preflightWarnings(): String {
        val sb = StringBuilder()
        if (!link.isOpen) sb.append("- Sem conexao UDP (toque Conectar)\n")
        else if (!link.hasTelemetry) sb.append("- Conectado, mas sem telemetria do drone\n")
        val v = synchronized(telemetry) { telemetry.voltage }
        if (v != null && v > 0.1 && v < 7.2) {
            sb.append(String.format(Locale.US, "- Bateria baixa: %.1f V\n", v))
        }
        val sat = synchronized(telemetry) { telemetry.satellites }
        if (sat != null && sat < 6) sb.append("- Poucos satelites: $sat (min. 6)\n")
        if (lastGps == null) sb.append("- GPS do drone sem fix\n")
        if (!droneWifi()) sb.append("- WiFi do drone nao detectado\n")
        return sb.toString()
    }

    /** Salva o plano em JSON (vai junto no ZIP de logs). */
    private fun saveMissionPlan(m: MissionPlanner.Mission) {
        try {
            val dir = File(getExternalFilesDir(null) ?: filesDir, "missions").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val f = File(dir, "mission-$stamp.json")
            val root = JSONObject()
            root.put("app", "DroneControl")
            root.put("gerado", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(Date()))
            root.put("altitude_m", m.waypoints.firstOrNull()?.alt ?: 0.0)
            root.put("velocidade_ms", m.waypoints.firstOrNull()?.speed ?: 0.0)
            root.put("camera", spCam.selectedItem?.toString() ?: "?")
            root.put("gsd_cm", m.gsdCm)
            root.put("fotos", m.photos)
            root.put("distancia_m", m.distance)
            root.put("tempo_s", m.timeS)
            root.put("faixa_m", m.lineGap)
            root.put("intervalo_foto_m", m.shotGap)
            root.put("intervalo_foto_s", m.photoIntervalS)
            root.put("poligono", JSONArray().apply {
                for (p in polyPoints) put(JSONArray().put(p.latitude).put(p.longitude))
            })
            root.put("waypoints", JSONArray().apply {
                for (w in m.waypoints) {
                    put(JSONObject().put("lat", w.lat).put("lon", w.lon).put("alt", w.alt).put("speed", w.speed))
                }
            })
            root.put("fotos_pontos", JSONArray().apply {
                for (p in m.photoPoints) put(JSONArray().put(p.first).put(p.second))
            })
            f.writeText(root.toString(2))
            Logger.log("MISSION", "plano salvo: ${f.absolutePath} (${f.length()} bytes)")
        } catch (e: Exception) {
            Logger.error("MISSION", "falha ao salvar plano: $e")
        }
    }

    // EXIF GPS rational com denominador inteiro (num/100).
    private fun rational(v: Double): String {
        val num = (v * 100.0).roundToInt()
        return "$num/100"
    }

    private fun geotag(file: File, shot: ShotInfo) {
        val exif = ExifInterface(file.absolutePath)
        if (shot.lat != null && shot.lon != null) exif.setLatLong(shot.lat, shot.lon)
        if (shot.alt != null) {
            exif.setAttribute(ExifInterface.TAG_GPS_ALTITUDE, rational(kotlin.math.abs(shot.alt)))
            exif.setAttribute(ExifInterface.TAG_GPS_ALTITUDE_REF, if (shot.alt >= 0) "0" else "1")
        }
        if (shot.yaw != null) {
            var yaw = shot.yaw % 360.0
            if (yaw < 0) yaw += 360.0
            exif.setAttribute(ExifInterface.TAG_GPS_TRACK, rational(yaw))
            exif.setAttribute(ExifInterface.TAG_GPS_TRACK_REF, "T")
        }
        if (shot.speedH != null) {
            exif.setAttribute(ExifInterface.TAG_GPS_SPEED, rational(shot.speedH * 3.6))
            exif.setAttribute(ExifInterface.TAG_GPS_SPEED_REF, "K")
        }
        val local = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US)
        val utc = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val date = Date(shot.timeMs)
        exif.setAttribute(ExifInterface.TAG_DATETIME, local.format(date))
        exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, local.format(date))
        if (shot.lat != null && shot.lon != null) {
            val u = utc.format(date)
            exif.setAttribute(ExifInterface.TAG_GPS_DATESTAMP, u.substring(0, 10))
            exif.setAttribute(ExifInterface.TAG_GPS_TIMESTAMP, u.substring(11))
        }
        val desc = buildString {
            append("Drone HfunPro")
            if (shot.volt != null) append(" | V=${String.format(Locale.US, "%.1f", shot.volt)}")
            if (shot.sat != null) append(" | sat=${shot.sat}")
            if (shot.dist != null) append(" | dist=${shot.dist}m")
        }
        exif.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, desc)
        exif.saveAttributes()
    }

    private fun generateMission() {
        val alt = edAlt.text.toString().toDoubleOrNull()
        val ovPct = edOverlap.text.toString().toDoubleOrNull()
        val spd = edSpeed.text.toString().toDoubleOrNull()
        if (alt == null || alt !in DroneProtocol.MIN_WAYPOINT_ALT.toDouble()..DroneProtocol.MAX_WAYPOINT_ALT.toDouble()) {
            lastMsg = "Altitude invalida: use ${DroneProtocol.MIN_WAYPOINT_ALT} a ${DroneProtocol.MAX_WAYPOINT_ALT} m (limite do protocolo)"
            refreshStatus()
            return
        }
        if (ovPct == null || ovPct !in 0.0..95.0) {
            lastMsg = "Sobreposicao invalida (0 a 95%)"
            refreshStatus()
            return
        }
        if (spd == null || spd !in 0.1..DroneProtocol.MAX_WAYPOINT_SPEED) {
            lastMsg = "Velocidade invalida (0,1 a ${DroneProtocol.MAX_WAYPOINT_SPEED} m/s)"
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
        Logger.log(
            "MISSION",
            "gerar: alt=$alt m, sobreposicao=$ovPct%, velocidade=$spd m/s, " +
                "camera=${cam.name} (${cam.imageW}x${cam.imageH}), vertices=${poly.size}, " +
                "pontosArea=${polyPoints.size}"
        )
        lastMsg = "Gerando missao..."
        refreshStatus()
        Thread({
            var m: MissionPlanner.Mission? = null
            var err: String? = null
            try {
                m = MissionPlanner.plan(poly, alt, cam, ovPct / 100.0, ovPct / 100.0, spd)
            } catch (e: Exception) {
                err = e.message
                Logger.error("MISSION", "falha ao gerar missao: ${e.javaClass.simpleName}: ${e.message}")
            }
            runOnUiThread {
                generatingMission = false
                if (destroyed || isDestroyed) return@runOnUiThread
                val mission = m
                if (mission != null) {
                    Logger.log(
                        "MISSION",
                        "gerada: ${mission.waypoints.size} waypoints, ${mission.photoPoints.size} fotos, " +
                            "${String.format(Locale.US, "%.1f m", mission.distance)}, " +
                            "${String.format(Locale.US, "~%.1f min", mission.timeS / 60.0)}, " +
                            "GSD ${String.format(Locale.US, "%.2f cm", mission.gsdCm)}, " +
                            "faixa ${String.format(Locale.US, "%.1f m", mission.lineGap)}, " +
                            "foto a cada ${String.format(Locale.US, "%.1f m / %.1f s", mission.shotGap, mission.photoIntervalS)}"
                    )
                    showMission(mission)
                } else {
                    lastMsg = "Erro: ${err ?: "falha ao gerar missao"}"
                    refreshStatus()
                }
            }
        }, "mission-plan").apply {
            isDaemon = true
            start()
        }
    }

    private fun showMission(m: MissionPlanner.Mission) {
        if (m.waypoints.size > DroneProtocol.MAX_WAYPOINT_INDEX + 1) {
            lastMsg = "Area grande demais (${m.waypoints.size} pts); reduza a area"
            Toast.makeText(this, lastMsg, Toast.LENGTH_LONG).show()
            refreshStatus()
            return
        }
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
        val photoPts = m.photoPoints.map { GeoPoint(it.first, it.second) }
        val overlay = object : Overlay() {
            private val paint = Paint().apply {
                color = Color.RED
                style = Paint.Style.FILL
                isAntiAlias = true
            }
            override fun draw(canvas: Canvas, mapView: MapView, shadow: Boolean) {
                if (shadow) return
                val pt = Point()
                for (gp in photoPts) {
                    mapView.projection.toPixels(gp, pt)
                    canvas.drawCircle(pt.x.toFloat(), pt.y.toFloat(), 5f, paint)
                }
            }
        }
        map.overlays.add(overlay)
        photoPointsOverlay = overlay
        val all = polyPoints + m.waypoints.map { GeoPoint(it.lat, it.lon) }
        zoomToPoints(all)
        map.invalidate()

        val summary = String.format(
            Locale.US, "%d fotos, %.0f m, ~%.0f min, GSD %.1f cm, foto a cada %.1f s",
            m.photos, m.distance, m.timeS / 60.0, m.gsdCm, m.photoIntervalS
        )
        lastMsg = "Missao: $summary"
        refreshStatus()
        Logger.log("MISSION", "mostrando missao: $summary | ${m.waypoints.size} waypoints | ${m.photoPoints.size} fotos")
        saveMissionPlan(m)
        val batches = (m.waypoints.size + DroneProtocol.MAX_WAYPOINTS - 1) / DroneProtocol.MAX_WAYPOINTS
        val batchNote = if (batches > 1) {
            "\n\nAtencao: o protocolo envia em lotes de ${DroneProtocol.MAX_WAYPOINTS} pontos; serao $batches lotes."
        } else ""
        val altText = String.format(Locale.US, "%.0f", m.waypoints.firstOrNull()?.alt ?: 0.0)
        val warnings = preflightWarnings()
        if (warnings.isNotEmpty()) {
            Logger.warn("MISSION", "avisos de pre-voo:\n$warnings")
        }
        val warnText = if (warnings.isNotEmpty()) "\n\nAvisos:\n$warnings" else ""
        AlertDialog.Builder(this)
            .setTitle("Enviar missao?")
            .setMessage("$summary\n\nAltura: $altText m\nPontos de voo: ${m.waypoints.size}\nPontos de foto: ${m.photoPoints.size}$batchNote$warnText\n\nEnviar para o drone agora?")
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
            Logger.warn("WP", "envio cancelado: link fechado")
            lastMsg = "Toque Conectar antes de enviar"
            refreshStatus()
            return
        }
        Logger.log(
            "WP",
            "envio solicitado: ${m.waypoints.size} pontos, alt=${m.waypoints.firstOrNull()?.alt}, " +
                "vel=${m.waypoints.firstOrNull()?.speed}, gps=${lastGps}, telemetria=${link.hasTelemetry}"
        )
        sendingMission = true
        Thread({
            val n = if (destroyed) 0 else try {
                link.sendWaypoints(m.waypoints)
            } catch (e: Exception) {
                Logger.error("WP", "send err: ${e.javaClass.simpleName}: ${e.message}")
                0
            }
            Logger.log("WP", "resultado do envio: $n/${m.waypoints.size} waypoints")
            sendingMission = false
            runOnUiThread {
                if (destroyed || isDestroyed) return@runOnUiThread
                // So ativa a missao (e o rastreamento de fotos/waypoints) se o
                // envio foi completo; envio parcial nao ativa rastreamento, para
                // evitar disparos/fotos para pontos que o drone nao recebeu.
                if (n == m.waypoints.size && n > 0) {
                    missionActive = true
                    nextPhotoIdx = 0
                    nextWpIdx = 0
                    remainingPhotosCount = m.photoPoints.size
                    missionSpeed = m.waypoints.firstOrNull()?.speed ?: (edSpeed.text.toString().toDoubleOrNull() ?: 5.0)
                    lastMission = m
                    lastAutoPhotoTriggered = -1
                    lowBatteryRthTriggered = false
                    homeLat = lastGps?.first
                    homeLon = lastGps?.second
                } else {
                    missionActive = false
                    lastMission = null
                }
                lastMsg = when {
                    n == m.waypoints.size -> "Missao enviada (${n} pts)"
                    n == 0 -> "Missao nao enviada (veja o log)"
                    else -> "Envio interrompido ($n/${m.waypoints.size})"
                }
                refreshStatus()
            }
        }, "mission-send").apply {
            isDaemon = true
            start()
        }
    }

    private fun clearRoute() {
        for (r in routeOverlays) map.overlays.remove(r)
        routeOverlays.clear()
        photoPointsOverlay?.let { map.overlays.remove(it) }
        photoPointsOverlay = null
        lastMission = null
        missionActive = false
        nextPhotoIdx = 0
        nextWpIdx = 0
        remainingPhotosCount = 0
        remainingDistanceM = 0.0
        remainingTimeS = 0.0
        lastAutoPhotoTriggered = -1
        lowBatteryRthTriggered = false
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
            val alt = m.waypoints.firstOrNull()?.alt ?: (edAlt.text.toString().toDoubleOrNull() ?: 30.0)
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

    private fun updateMissionProgress(lat: Double, lon: Double) {
        val m = lastMission ?: return
        if (!missionActive) return
        // Avanca o indice de fotos tiradas conforme o drone chega perto.
        while (nextPhotoIdx < m.photoPoints.size) {
            val (plat, plon) = m.photoPoints[nextPhotoIdx]
            if (distanceM(lat, lon, plat, plon) <= 12.0) nextPhotoIdx++ else break
        }
        // Dispara uma foto por ponto recem-passado. Se a foto anterior ainda
        // esta sendo baixada, deixa os indices pendentes para o proximo ciclo
        // (evita perder disparos e evitar duplicatas).
        if (autoPhotoEnabled && missionActive && link.isOpen) {
            while (lastAutoPhotoTriggered + 1 < nextPhotoIdx && !photoInProgress) {
                lastAutoPhotoTriggered++
                requestPhoto(true)
            }
        }
        while (nextWpIdx < m.waypoints.size) {
            val w = m.waypoints[nextWpIdx]
            if (distanceM(lat, lon, w.lat, w.lon) <= 12.0) nextWpIdx++ else break
        }
        remainingPhotosCount = m.photoPoints.size - nextPhotoIdx
        var rem = 0.0
        if (nextWpIdx < m.waypoints.size) {
            rem += distanceM(lat, lon, m.waypoints[nextWpIdx].lat, m.waypoints[nextWpIdx].lon)
            for (i in nextWpIdx until m.waypoints.size - 1) {
                rem += distanceM(m.waypoints[i].lat, m.waypoints[i].lon, m.waypoints[i + 1].lat, m.waypoints[i + 1].lon)
            }
        }
        remainingDistanceM = rem
        val spd = synchronized(telemetry) {
            val s = telemetry.speedH
            if (s != null && s > 0.5) s else (m.waypoints.firstOrNull()?.speed ?: missionSpeed)
        }
        remainingTimeS = rem / if (spd > 0.5) spd else 0.5
    }

    private fun applyFlightMode() {
        val density = resources.displayMetrics.density
        val corner = (150 * density).toInt()
        val margin = (8 * density).toInt()
        val full = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
        val cornerMap = FrameLayout.LayoutParams(corner, corner).apply {
            gravity = android.view.Gravity.BOTTOM or android.view.Gravity.END
            setMargins(margin, margin, margin, (200 * density).toInt())
        }
        val bottomVideo = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            (120 * density).toInt(),
            android.view.Gravity.BOTTOM
        )
        // Camera cheia so faz sentido com o video ligado; sem video o mapa
        // continua em tela cheia para nao deixar area preta.
        val showCamera = flightMode && videoWanted

        if (showCamera) {
            videoView.layoutParams = full
            map.layoutParams = cornerMap
            videoView.visibility = View.VISIBLE
            map.visibility = View.VISIBLE
            map.bringToFront()
            findViewById<LinearLayout>(R.id.topPanel).visibility = View.GONE
            findViewById<TextView>(R.id.hud).visibility = View.VISIBLE
            lastMsg = "Modo voo: camera cheia, mapa no canto"
        } else {
            map.layoutParams = full
            videoView.layoutParams = bottomVideo
            videoView.visibility = if (videoWanted) View.VISIBLE else View.GONE
            map.visibility = View.VISIBLE
            findViewById<LinearLayout>(R.id.topPanel).visibility = View.VISIBLE
            findViewById<TextView>(R.id.hud).visibility = View.GONE
            lastMsg = if (flightMode) "Modo voo: ligue o video para camera cheia"
            else "Modo planejamento"
            // O video fica logo acima do painel de botoes, sem ficar escondido.
            val bottomPanel = findViewById<LinearLayout>(R.id.bottomPanel)
            bottomPanel.post {
                if (destroyed || isDestroyed) return@post
                val lp = videoView.layoutParams as? FrameLayout.LayoutParams ?: return@post
                lp.bottomMargin = bottomPanel.height
                videoView.layoutParams = lp
                videoView.requestLayout()
            }
        }
        findViewById<LinearLayout>(R.id.bottomPanel).bringToFront()
        map.requestLayout()
        videoView.requestLayout()
        refreshStatus()
    }

    /** Habilita/desabilita acoes conforme conexao, area e video. */
    private fun updateButtons() {
        val connected = link.isOpen && link.hasTelemetry
        val hasArea = polyPoints.isNotEmpty()
        val hasEnoughArea = polyPoints.size >= 3

        findViewById<Button>(R.id.btnConnect).apply {
            isEnabled = !connected
            text = if (connected) "Conectado" else if (link.isOpen) "Conectando..." else "Conectar"
        }
        findViewById<Button>(R.id.btnMission).isEnabled =
            !generatingMission && !sendingMission
        findViewById<Button>(R.id.btnClosePoly).isEnabled = hasEnoughArea && !polyClosed
        findViewById<Button>(R.id.btnUndo).isEnabled = hasArea
        findViewById<Button>(R.id.btnClear).isEnabled = hasArea || routeOverlays.isNotEmpty()
        findViewById<Button>(R.id.btnPhoto).isEnabled = connected
        findViewById<Button>(R.id.btnRTH).isEnabled = connected
        findViewById<Button>(R.id.btnVidStart).isEnabled = connected && !videoWanted
        findViewById<Button>(R.id.btnVidStop).isEnabled = videoWanted
        findViewById<Button>(R.id.btnStop).isEnabled = connected || videoWanted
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
        val missionLine = if (missionActive) {
            String.format(
                Locale.US,
                "\nMissao: fotos rest. %d | dist. rest. %.0fm | tempo ~%.1fmin",
                remainingPhotosCount, remainingDistanceM, remainingTimeS / 60.0
            )
        } else ""
        val battWarn = synchronized(telemetry) {
            val v = telemetry.voltage
            if (v != null && v > 0.0 && v < 7.0) " | Bateria baixa" else ""
        }
        tvStatus.text = "$wifi | $gps\n$t$battWarn | $lastMsg$missionLine"
        findViewById<TextView>(R.id.hud).text = tvStatus.text
        updateButtons()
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
        Logger.log("APP", "onResume")
        map.onResume()
        refreshStatus()
        handler.removeCallbacks(statusTick)
        handler.post(statusTick)
        handler.removeCallbacks(heartbeatTick)
        handler.post(heartbeatTick)
        if (videoWanted && surface != null && videoDecoder == null) {
            videoDecoder = VideoDecoder(surface!!)
            videoDecoder?.start()
        }
    }

    override fun onPause() {
        Logger.log("APP", "onPause | ${link.statsLine()}")
        handler.removeCallbacks(statusTick)
        handler.removeCallbacks(heartbeatTick)
        map.onPause()
        videoDecoder?.stop()
        videoDecoder = null
        super.onPause()
    }

    override fun onDestroy() {
        Logger.log("APP", "onDestroy | ${link.statsLine()}")
        destroyed = true
        timerPhotoEnabled = false
        timerPhotoHandler.removeCallbacksAndMessages(null)
        handler.removeCallbacksAndMessages(null)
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
