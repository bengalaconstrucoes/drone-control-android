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
        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1280, 720)
            codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec?.configure(format, surface, null, 0)
            codec?.start()
            val socket = Socket(DroneProtocol.DRONE_IP, DroneProtocol.TCP_PORT)
            val input = socket.getInputStream()
            val buf = ByteArray(65536)
            running = true
            while (running) {
                val n = input.read(buf)
                if (n <= 0) break
                val idx = codec?.dequeueInputBuffer(10000) ?: -1
                if (idx >= 0) {
                    val ib = codec?.getInputBuffer(idx)
                    ib?.clear()
                    ib?.put(buf, 0, n)
                    codec?.queueInputBuffer(idx, 0, n, 0, 0)
                }
                val info = MediaCodec.BufferInfo()
                var outIdx = codec?.dequeueOutputBuffer(info, 10000) ?: -1
                while (outIdx >= 0) {
                    codec?.releaseOutputBuffer(outIdx, true)
                    outIdx = codec?.dequeueOutputBuffer(info, 0) ?: -1
                }
            }
            socket.close()
        } catch (e: Exception) {
            Log.e("VideoDecoder", "err: $e")
        } finally {
            codec?.stop()
            codec?.release()
            codec = null
        }
    }

    fun start() { if (!running) thread.start() }
    fun stop() { running = false }
}
