package com.hy.dronecontrol

import android.media.MediaCodec
import android.media.MediaFormat
import android.util.Log
import android.view.Surface
import java.net.Socket

class VideoDecoder(private val surface: Surface) {
    private var codec: MediaCodec? = null
    private var running = false
    private val thread = Thread {
        val mimes = listOf(MediaFormat.MIMETYPE_VIDEO_AVC, MediaFormat.MIMETYPE_VIDEO_HEVC)
        for (mime in mimes) {
            try {
                val format = MediaFormat.createVideoFormat(mime, 1280, 720)
                codec = MediaCodec.createDecoderByType(mime)
                codec?.configure(format, surface, null, 0)
                codec?.start()
                val socket = Socket(DroneProtocol.DRONE_IP, DroneProtocol.TCP_PORT)
                val input = socket.getInputStream()
                val buf = ByteArray(65536)
                running = true
                var ok = false
                while (running) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    val idx = codec?.dequeueInputBuffer(10000) ?: -1
                    if (idx >= 0) {
                        val ib = codec?.getInputBuffer(idx)
                        ib?.clear()
                        ib?.put(buf, 0, n)
                        codec?.queueInputBuffer(idx, 0, n, 0, 0)
                        ok = true
                    }
                    val info = MediaCodec.BufferInfo()
                    var outIdx = codec?.dequeueOutputBuffer(info, 10000) ?: -1
                    while (outIdx >= 0) {
                        codec?.releaseOutputBuffer(outIdx, true)
                        outIdx = codec?.dequeueOutputBuffer(info, 0) ?: -1
                    }
                }
                socket.close()
                if (ok) break
            } catch (e: Exception) {
                Log.e("VideoDecoder", "err $mime: $e")
                codec?.stop()
                codec?.release()
                codec = null
                running = false
            }
        }
    }
    fun start() { if (!running) thread.start() }
    fun stop() { running = false }
}
