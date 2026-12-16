package com.hy.dronecontrol

import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Log de campo do DroneControl.
 *
 * - Uma sessao por execucao em `drone-control.log`; ao abrir o app, a sessao
 *   anterior e movida para `logs/session-<data>.log` (mantem as 30 ultimas).
 * - Crash handler grava `logs/crash-<data>.txt` com stack trace + ultimas
 *   linhas, e o proximo inicio avisa que houve falha.
 * - Buffer em memoria (ultimas 400 linhas) para a tela de logs e para o crash.
 * - `exportBundle()` gera um ZIP com log atual, sessoes, crashes, voos e missoes
 *   para enviar por WhatsApp/e-mail e diagnosticar depois.
 * - CSV de voo: hora,lat,lon,alt,yaw,volt,sat,speedH,speedV,roll,pitch,dist.
 */
object Logger {
    enum class Level(val letter: Char, val priority: Int) {
        DEBUG('D', Log.DEBUG),
        INFO('I', Log.INFO),
        WARN('W', Log.WARN),
        ERROR('E', Log.ERROR)
    }

    private const val TAG = "Logger"
    private const val MAX_LOG_BYTES = 8L * 1024 * 1024
    private const val MAX_SESSIONS = 30
    private const val MAX_CRASHES = 10
    private const val MAX_LINE_CHARS = 8000
    private const val RING_LINES = 400
    private const val FLIGHT_MIN_INTERVAL_MS = 250L

    private val lock = Any()
    private val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private val sdfFile = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
    private val limited = ConcurrentHashMap<String, Long>()
    private val ring = ArrayDeque<String>()

    private var appCtx: Context? = null
    private var baseDir: File? = null
    private var logDir: File? = null
    private var file: File? = null
    private var writer: BufferedWriter? = null
    private var writesSinceCheck = 0
    private var sessionStartedMs = 0L
    private var appVersion = "?"
    private var crashDetected: File? = null
    private var crashHandlerInstalled = false

    private var flightFile: File? = null
    private var lastFlight = 0L

    // ---------------------------------------------------------------- init

    fun init(ctx: Context) {
        synchronized(lock) {
            if (writer != null) {
                log("APP", "Logger ja iniciado")
                return
            }
            try {
                appCtx = ctx.applicationContext
                val dir = ctx.getExternalFilesDir(null) ?: ctx.filesDir
                baseDir = dir
                val ld = File(dir, "logs")
                if (!ld.exists()) ld.mkdirs()
                logDir = ld
                appVersion = versionName(ctx)
                rotatePreviousSession(dir, ld)
                prune(ld, "session-", MAX_SESSIONS)
                prune(ld, "crash-", MAX_CRASHES)
                detectCrash(ctx, ld)
                file = File(dir, "drone-control.log")
                writer = BufferedWriter(
                    OutputStreamWriter(FileOutputStream(file, true), Charsets.UTF_8)
                )
                sessionStartedMs = System.currentTimeMillis()
                writeHeader()
                installCrashHandler()
            } catch (e: Throwable) {
                Log.e(TAG, "init err: $e")
            }
        }
    }

    private fun versionName(ctx: Context): String = try {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        @Suppress("DEPRECATION")
        "${pi.versionName} (${pi.versionCode})"
    } catch (_: Exception) {
        "?"
    }

    private fun rotatePreviousSession(dir: File, ld: File) {
        val cur = File(dir, "drone-control.log")
        if (!cur.exists() || cur.length() <= 0L) return
        val whenMs = cur.lastModified().takeIf { it > 0L } ?: System.currentTimeMillis()
        var dest = File(ld, "session-${fileStamp(whenMs)}.log")
        var n = 1
        while (dest.exists()) {
            dest = File(ld, "session-${fileStamp(whenMs)}-$n.log")
            n++
        }
        val moved = try { cur.renameTo(dest) } catch (_: Exception) { false }
        if (!moved) {
            try {
                cur.copyTo(dest, overwrite = true)
                cur.delete()
            } catch (e: Exception) {
                Log.e(TAG, "rotate err: $e")
            }
        }
    }

    private fun detectCrash(ctx: Context, ld: File) {
        val newestCrash = newest(ld, "crash-", ".txt")
        val prefs = try {
            ctx.getSharedPreferences("dronecontrol-logger", Context.MODE_PRIVATE)
        } catch (_: Exception) {
            null
        }
        val seen = prefs?.getString("lastCrash", null)
        crashDetected = if (newestCrash != null && newestCrash.name != seen) newestCrash else null
        if (prefs != null) {
            try {
                prefs.edit().putString("lastCrash", newestCrash?.name ?: "").apply()
            } catch (_: Exception) {
            }
        }
    }

    private fun writeHeader() {
        val ctx = appCtx
        log("SESSION", "=== inicio ${stamp()} | versao $appVersion ===")
        log("DEVICE", deviceInfo(ctx))
        crashDetected?.let {
            warn("SESSION", "execucao anterior terminou com erro: ${it.name} (${it.length()} bytes)")
        }
        log("PATHS", "log=${file?.absolutePath} | sessoes=${logDir?.absolutePath}")
    }

    private fun deviceInfo(ctx: Context?): String {
        val sb = StringBuilder()
        sb.append("modelo=").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
        sb.append(" device=").append(Build.DEVICE)
        sb.append(" android=").append(Build.VERSION.RELEASE).append(" (sdk ").append(Build.VERSION.SDK_INT).append(')')
        sb.append(" app=").append(appVersion)
        sb.append(" locale=").append(Locale.getDefault())
        sb.append(" tz=").append(TimeZone.getDefault().id)
        sb.append(" heapMaxMB=").append(Runtime.getRuntime().maxMemory() / (1024 * 1024))
        try {
            val dir = baseDir
            if (dir != null) sb.append(" livreMB=").append(dir.usableSpace / (1024 * 1024))
        } catch (_: Exception) {
        }
        try {
            if (ctx != null) {
                val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                val active = cm?.activeNetworkInfo
                sb.append(" rede=").append(active?.typeName ?: "?").append('/').append(active?.state ?: "?")
            }
        } catch (_: Exception) {
        }
        return sb.toString()
    }

    // ---------------------------------------------------------------- write

    private fun stamp(now: Long = System.currentTimeMillis()): String =
        synchronized(lock) { sdf.format(Date(now)) }

    private fun fileStamp(now: Long = System.currentTimeMillis()): String =
        synchronized(lock) { sdfFile.format(Date(now)) }

    private fun formatTime(now: Long): String = synchronized(lock) { sdf.format(Date(now)) }

    fun log(tag: String, msg: String) = write(Level.INFO, tag, msg)

    fun debug(tag: String, msg: String) = write(Level.DEBUG, tag, msg)

    fun warn(tag: String, msg: String) = write(Level.WARN, tag, msg)

    fun error(tag: String, msg: String) = write(Level.ERROR, tag, msg)

    fun state(msg: String) = write(Level.INFO, "STATE", msg)

    fun log(level: Level, tag: String, msg: String) = write(level, tag, msg)

    /** Loga no maximo uma vez a cada [minIntervalMs] para a mesma chave. */
    fun logLimited(key: String, tag: String, msg: String, minIntervalMs: Long = 5000L) {
        val now = System.currentTimeMillis()
        val prev = limited[key]
        if (prev != null && now - prev < minIntervalMs) return
        limited[key] = now
        write(Level.INFO, tag, msg)
    }

    private fun write(level: Level, tag: String, msg: String) {
        val clean = if (msg.length > MAX_LINE_CHARS) msg.take(MAX_LINE_CHARS) + "...(cortado)" else msg
        try {
            Log.println(level.priority, "DC-${tag.take(18)}", clean)
        } catch (_: Throwable) {
        }
        synchronized(lock) {
            try {
                val line = "${sdf.format(Date())} ${level.letter} [$tag] ${Thread.currentThread().name}: $clean"
                ring.addLast(line)
                while (ring.size > RING_LINES) ring.removeFirst()
                val w = writer ?: return
                w.write(line)
                w.newLine()
                w.flush()
                writesSinceCheck++
                maybeRotate()
            } catch (e: Throwable) {
                Log.e(TAG, "write err: $e")
            }
        }
    }

    private fun maybeRotate() {
        if (writesSinceCheck >= 200) {
            writesSinceCheck = 0
            rotateIfNeeded()
        }
    }

    private fun rotateIfNeeded() {
        val f = file ?: return
        if (f.length() <= MAX_LOG_BYTES) return
        try {
            writer?.flush()
            writer?.close()
            writer = null
            val ld = logDir
            if (ld != null) {
                var dest = File(ld, "session-${fileStamp()}-rot.log")
                var n = 1
                while (dest.exists()) {
                    dest = File(ld, "session-${fileStamp()}-rot$n.log")
                    n++
                }
                f.renameTo(dest)
            }
            f.writeText("")
            writer = BufferedWriter(
                OutputStreamWriter(FileOutputStream(f, true), Charsets.UTF_8)
            )
            write(Level.WARN, "LOG", "log rotacionado (${MAX_LOG_BYTES / (1024 * 1024)} MB)")
        } catch (e: Throwable) {
            Log.e(TAG, "rotateIfNeeded err: $e")
        }
    }

    fun flush() {
        synchronized(lock) {
            try { writer?.flush() } catch (_: Throwable) { }
        }
    }

    private fun closeWriter() {
        synchronized(lock) {
            try { writer?.flush() } catch (_: Throwable) { }
            try { writer?.close() } catch (_: Throwable) { }
            writer = null
        }
    }

    // ---------------------------------------------------------------- crash

    private fun installCrashHandler() {
        if (crashHandlerInstalled) return
        crashHandlerInstalled = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try { writeCrash(thread, error) } catch (_: Throwable) { }
            try { previous?.uncaughtException(thread, error) } catch (_: Throwable) { }
        }
    }

    private fun writeCrash(thread: Thread, error: Throwable) {
        val ld = logDir
        val sw = StringWriter()
        try { PrintWriter(sw).use { error.printStackTrace(it) } } catch (_: Throwable) { }
        val text = buildString {
            append("CRASH ").append(stamp()).append('\n')
            append("thread=").append(thread.name).append('\n')
            append("device: ").append(deviceInfo(appCtx)).append('\n')
            append("erro: ").append(error.javaClass.name).append(": ").append(error.message).append('\n')
            append("\n--- stack trace ---\n").append(sw)
            append("\n--- ultimas linhas do log ---\n")
            append(recent(RING_LINES).joinToString("\n"))
        }
        if (ld != null) {
            try {
                val f = File(ld, "crash-${fileStamp()}.txt")
                f.writeText(text)
                write(Level.ERROR, "CRASH", "falha registrada em ${f.name}: ${error.javaClass.simpleName}: ${error.message}")
            } catch (_: Throwable) { }
        }
        closeWriter()
    }

    fun lastCrash(): File? = crashDetected

    // ---------------------------------------------------------------- api

    fun hexString(data: ByteArray): String {
        val sb = StringBuilder(data.size * 3)
        for (b in data) sb.append(String.format(Locale.US, "%02X ", b.toInt() and 0xFF))
        return sb.toString().trim()
    }

    fun hex(tag: String, data: ByteArray) {
        log(tag, "hex(${data.size}): ${hexString(data)}")
    }

    fun append(msg: String) = log("APP", msg)

    fun path(): String = file?.absolutePath ?: ""

    fun logDirPath(): String = logDir?.absolutePath ?: ""

    fun basePath(): String = baseDir?.absolutePath ?: ""

    fun recent(max: Int = 200): List<String> = synchronized(lock) {
        if (max <= 0) return emptyList()
        val n = minOf(max, ring.size)
        ring.toList().takeLast(n)
    }

    fun sessionStartMs(): Long = sessionStartedMs

    // ---------------------------------------------------------------- voo

    fun startFlight() {
        synchronized(lock) {
            if (flightFile != null) return
            try {
                val dir = baseDir ?: return
                val stamp = fileStamp()
                val f = File(dir, "flight-$stamp.csv")
                f.writeText("hora,lat,lon,alt,yaw,volt,sat,speedH,speedV,roll,pitch,dist\n")
                flightFile = f
                lastFlight = 0L
                log("FLIGHT", "log de voo: ${f.absolutePath}")
            } catch (e: Exception) {
                Log.e(TAG, "flight start err: $e")
            }
        }
    }

    fun stopFlight() {
        synchronized(lock) {
            val f = flightFile ?: return
            log("FLIGHT", "log de voo encerrado: ${f.absolutePath} (${f.length()} bytes)")
            flightFile = null
        }
    }

    fun flightPath(): String = flightFile?.absolutePath ?: ""

    fun flight(lat: Double, lon: Double, alt: Double?, yaw: Double?, volt: Double?, sat: Int?) {
        flight(lat, lon, alt, yaw, volt, sat, null, null, null, null, null)
    }

    fun flight(
        lat: Double,
        lon: Double,
        alt: Double?,
        yaw: Double?,
        volt: Double?,
        sat: Int?,
        speedH: Double?,
        speedV: Double?,
        roll: Double?,
        pitch: Double?,
        dist: Int?
    ) {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val f = flightFile ?: return
            if (now - lastFlight < FLIGHT_MIN_INTERVAL_MS) return
            lastFlight = now
            try {
                val line = String.format(
                    Locale.US, "%s,%.7f,%.7f,%s,%s,%s,%s,%s,%s,%s,%s,%s",
                    formatTime(now), lat, lon,
                    alt?.let { String.format(Locale.US, "%.1f", it) } ?: "",
                    yaw?.let { String.format(Locale.US, "%.2f", it) } ?: "",
                    volt?.let { String.format(Locale.US, "%.2f", it) } ?: "",
                    sat?.toString() ?: "",
                    speedH?.let { String.format(Locale.US, "%.2f", it) } ?: "",
                    speedV?.let { String.format(Locale.US, "%.2f", it) } ?: "",
                    roll?.let { String.format(Locale.US, "%.2f", it) } ?: "",
                    pitch?.let { String.format(Locale.US, "%.2f", it) } ?: "",
                    dist?.toString() ?: ""
                )
                BufferedWriter(OutputStreamWriter(FileOutputStream(f, true), Charsets.UTF_8)).use {
                    it.appendLine(line)
                }
            } catch (e: Exception) {
                Log.e(TAG, "flight write err: $e")
            }
        }
    }

    // ---------------------------------------------------------------- export

    /**
     * Gera um ZIP com tudo que ajuda a diagnosticar: log atual, ultimas
     * sessoes, crashes, CSV de voo e missoes (JSON/KML).
     */
    fun exportBundle(): File? {
        flush()
        val dir = baseDir ?: return null
        val ld = logDir
        val stamp = fileStamp()
        val out = File(dir, "drone-logs-$stamp.zip")
        try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(out))).use { zip ->
                file?.let { addEntry(zip, "drone-control.log", it) }
                addResumo(zip)
                ld?.let { d ->
                    newestFiles(d, "session-", ".log", 10).forEach { addEntry(zip, "logs/${it.name}", it) }
                    newestFiles(d, "crash-", ".txt", 10).forEach { addEntry(zip, "logs/${it.name}", it) }
                }
                newestFiles(dir, "flight-", ".csv", 10).forEach { addEntry(zip, it.name, it) }
                val missions = File(dir, "missions")
                newestFiles(missions, "mission-", ".json", 20).forEach { addEntry(zip, "missions/${it.name}", it) }
                newestFiles(missions, "mission-", ".kml", 20).forEach { addEntry(zip, "missions/${it.name}", it) }
                addEntry(zip, "missao.kml", File(dir, "missao.kml"))
            }
            log("LOG", "pacote de logs gerado: ${out.absolutePath} (${out.length()} bytes)")
            return out
        } catch (e: Exception) {
            error("LOG", "falha ao gerar pacote: $e")
            try { out.delete() } catch (_: Exception) { }
            return null
        }
    }

    private fun addResumo(zip: ZipOutputStream) {
        try {
            val txt = buildString {
                append("DroneControl - resumo de diagnostico\n")
                append(stamp()).append('\n')
                append(deviceInfo(appCtx)).append('\n')
                append("log atual: ").append(file?.absolutePath).append('\n')
                append("pasta de logs: ").append(logDir?.absolutePath).append('\n')
                append("sessao iniciada: ").append(formatTime(sessionStartedMs)).append('\n')
                append("\n--- ultimas ${RING_LINES} linhas ---\n")
                append(recent(RING_LINES).joinToString("\n"))
            }
            zip.putNextEntry(ZipEntry("resumo.txt"))
            zip.write(txt.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        } catch (_: Exception) {
        }
    }

    private fun addEntry(zip: ZipOutputStream, name: String, f: File) {
        if (!f.exists() || !f.isFile) return
        try {
            zip.putNextEntry(ZipEntry(name))
            f.inputStream().use { input -> input.copyTo(zip) }
            zip.closeEntry()
        } catch (e: Exception) {
            Log.e(TAG, "zip $name err: $e")
            try { zip.closeEntry() } catch (_: Exception) { }
        }
    }

    private fun newestFiles(dir: File?, prefix: String, suffix: String, max: Int): List<File> {
        if (dir == null || !dir.isDirectory) return emptyList()
        val files = dir.listFiles { f -> f.isFile && f.name.startsWith(prefix) && f.name.endsWith(suffix) }
            ?: return emptyList()
        return files.sortedByDescending { it.lastModified() }.take(max)
    }

    private fun newest(dir: File?, prefix: String, suffix: String): File? =
        newestFiles(dir, prefix, suffix, 1).firstOrNull()

    private fun prune(dir: File, prefix: String, keep: Int) {
        try {
            val files = dir.listFiles { f -> f.isFile && f.name.startsWith(prefix) } ?: return
            if (files.size <= keep) return
            files.sortedBy { it.lastModified() }
                .take(files.size - keep)
                .forEach { it.delete() }
        } catch (_: Exception) {
        }
    }

    /** Compartilha o ZIP de logs via WhatsApp/e-mail/Drive. */
    fun shareLogs(ctx: Context) {
        val zip = exportBundle() ?: return
        try {
            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", zip)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Logs DroneControl")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ctx.startActivity(Intent.createChooser(send, "Compartilhar logs"))
        } catch (e: Exception) {
            error("LOG", "share err: $e")
        }
    }
}
