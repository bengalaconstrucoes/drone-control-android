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
    private val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private val lock = Any()

    fun init(ctx: Context) {
        try {
            val dir = ctx.getExternalFilesDir(null) ?: ctx.filesDir
            val f = File(dir, "drone-control.log")
            file = f
            if (f.exists() && f.length() > 5 * 1024 * 1024) {
                val old = File(dir, "drone-control.log.old")
                f.renameTo(old)
            }
            append("=== Logger init ${sdf.format(Date())} ===")
        } catch (e: Exception) {
            Log.e("Logger", "init err: $e")
        }
    }

    fun log(tag: String, msg: String) {
        val line = "${sdf.format(Date())} [$tag] $msg"
        Log.d(tag, msg)
        synchronized(lock) {
            try {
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
}
