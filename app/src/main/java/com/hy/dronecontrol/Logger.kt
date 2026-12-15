package com.hy.dronecontrol

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Logger {
    private var file: File? = null
    private var baseDir: File? = null
    private var flightFile: File? = null
    private var lastFlight = 0L
    private val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private val lock = Any()

    // SimpleDateFormat nao e thread-safe; sempre formatar sob o lock.
    private fun stamp(now: Long = System.currentTimeMillis()): String =
        synchronized(lock) { sdf.format(Date(now)) }

    fun init(ctx: Context) {
        try {
            val dir = ctx.getExternalFilesDir(null) ?: ctx.filesDir
            baseDir = dir
            val f = File(dir, "drone-control.log")
            file = f
            if (f.exists() && f.length() > 5 * 1024 * 1024) {
                val old = File(dir, "drone-control.log.old")
                f.renameTo(old)
            }
            append("=== Logger init ${stamp()} ===")
        } catch (e: Exception) {
            Log.e("Logger", "init err: $e")
        }
    }

    fun log(tag: String, msg: String) {
        Log.d(tag, msg)
        synchronized(lock) {
            try {
                val line = "${sdf.format(Date())} [$tag] $msg" // ja sob lock
                file?.let { f ->
                    FileWriter(f, true).use { it.appendLine(line) }
                }
            } catch (e: Exception) {
                Log.e("Logger", "write err: $e")
            }
        }
    }

    fun hexString(data: ByteArray): String {
        val sb = StringBuilder()
        for (b in data) sb.append(String.format("%02X ", b.toInt() and 0xFF))
        return sb.toString().trim()
    }

    fun hex(tag: String, data: ByteArray) {
        log(tag, "hex(${data.size}): ${hexString(data)}")
    }

    fun append(msg: String) = log("APP", msg)

    fun path(): String = file?.absolutePath ?: ""

    // Log de voo em CSV para o geotag (tools/drone-gps): hora,lat,lon,alt,yaw,volt,sat
    fun startFlight() {
        synchronized(lock) {
            if (flightFile != null) return
            try {
                val dir = baseDir ?: return
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                val f = File(dir, "flight-$stamp.csv")
                f.writeText("hora,lat,lon,alt,yaw,volt,sat\n")
                flightFile = f
                lastFlight = 0L
                log("FLIGHT", "log de voo: ${f.absolutePath}")
            } catch (e: Exception) {
                Log.e("Logger", "flight start err: $e")
            }
        }
    }

    fun stopFlight() {
        synchronized(lock) { flightFile = null }
    }

    fun flightPath(): String = flightFile?.absolutePath ?: ""

    // Grava uma amostra a cada 400 ms.
    fun flight(lat: Double, lon: Double, alt: Double?, yaw: Double?, volt: Double?, sat: Int?) {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val f = flightFile ?: return
            if (now - lastFlight < 200) return
            lastFlight = now
            try {
                val line = String.format(
                    Locale.US, "%s,%.7f,%.7f,%s,%s,%s,%s",
                    sdf.format(Date(now)), lat, lon,
                    alt?.let { String.format(Locale.US, "%.1f", it) } ?: "",
                    yaw?.let { String.format(Locale.US, "%.2f", it) } ?: "",
                    volt?.let { String.format(Locale.US, "%.2f", it) } ?: "",
                    sat?.toString() ?: ""
                )
                FileWriter(f, true).use { it.appendLine(line) }
            } catch (e: Exception) {
                Log.e("Logger", "flight write err: $e")
            }
        }
    }
}
