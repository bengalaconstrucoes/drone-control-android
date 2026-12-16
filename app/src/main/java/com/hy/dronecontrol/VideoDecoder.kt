package com.hy.dronecontrol

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import java.net.InetSocketAddress
import java.net.Socket

// Le o stream de video (TCP 4646) e decodifica direto na SurfaceView.
// Tenta H.264; se falhar, tenta H.265.
class VideoDecoder(private val surface: Surface) {
    @Volatile private var running = false
    private var codec: MediaCodec? = null
    private var socket: Socket? = null
    private var thread: Thread? = null

    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "video-dec").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running = false
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
        try {
            codec?.stop()
        } catch (_: Exception) {
        }
        try {
            codec?.release()
        } catch (_: Exception) {
        }
        codec = null
        try {
            thread?.join(2000)
        } catch (_: InterruptedException) {
        }
        thread = null
    }

    private fun loop() {
        val mimes = listOf(MediaFormat.MIMETYPE_VIDEO_AVC, MediaFormat.MIMETYPE_VIDEO_HEVC)
        for (mime in mimes) {
            if (!running) return
            try {
                decode(mime)
            } catch (e: Exception) {
                Logger.log("VID", "erro $mime: $e")
            } finally {
                try {
                    codec?.stop()
                } catch (_: Exception) {
                }
                try {
                    codec?.release()
                } catch (_: Exception) {
                }
                codec = null
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
                socket = null
            }
        }
        running = false
    }

    private fun decode(mime: String) {
        val format = MediaFormat.createVideoFormat(mime, 1280, 720)
        val c = MediaCodec.createDecoderByType(mime)
        codec = c
        c.configure(format, surface, null, 0)
        c.start()
        Logger.log("VID", "decoder $mime configurado (1280x720)")

        val s = Socket()
        socket = s
        s.connect(InetSocketAddress(DroneProtocol.DRONE_IP, DroneProtocol.TCP_PORT), 3000)
        val input = s.getInputStream()
        val buf = ByteArray(65536)
        var pending: ByteArray? = null
        var bytes = 0L
        var frames = 0L
        var lastStats = System.currentTimeMillis()
        Logger.log("VID", "conectado $mime em ${DroneProtocol.DRONE_IP}:${DroneProtocol.TCP_PORT}")
        while (running) {
            val n = input.read(buf)
            if (n <= 0) {
                Logger.warn("VID", "stream encerrado $mime (bytes=$bytes frames=$frames)")
                break
            }
            bytes += n
            val chunk = if (pending == null) buf.copyOf(n) else pending!! + buf.copyOf(n)
            pending = null
            var pos = 0
            while (pos < chunk.size && running) {
                val idx = c.dequeueInputBuffer(10000)
                if (idx < 0) break
                val ib = c.getInputBuffer(idx)
                if (ib != null) {
                    ib.clear()
                    val len = minOf(chunk.size - pos, ib.remaining())
                    if (len > 0) ib.put(chunk, pos, len)
                    c.queueInputBuffer(idx, 0, len, 0, 0)
                    pos += len
                } else {
                    c.queueInputBuffer(idx, 0, 0, 0, 0)
                }
            }
            if (pos < chunk.size) pending = chunk.copyOfRange(pos, chunk.size)
            val info = MediaCodec.BufferInfo()
            var outIdx = c.dequeueOutputBuffer(info, 0)
            while (outIdx >= 0) {
                c.releaseOutputBuffer(outIdx, true)
                frames++
                outIdx = c.dequeueOutputBuffer(info, 0)
            }
            if (frames == 1L) Logger.log("VID", "primeiro frame decodificado ($mime)")
            val now = System.currentTimeMillis()
            if (now - lastStats >= 5000L) {
                lastStats = now
                Logger.log("VID", "stream $mime: ${bytes / 1024} KB, $frames frames")
            }
        }
    }
}
