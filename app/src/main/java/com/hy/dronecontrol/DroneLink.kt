package com.hy.dronecontrol

import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

class DroneLink {
    private val host = DroneProtocol.DRONE_IP
    private val port = DroneProtocol.UDP_PORT
    private var socket: DatagramSocket? = null
    private var running = false
    private val thread = Thread {
        val buf = ByteArray(4096)
        while (running) {
            try {
                val pkt = DatagramPacket(buf, buf.size)
                socket?.receive(pkt)
                val data = buf.copyOf(pkt.length)
                onPacket?.invoke(data)
            } catch (e: Exception) {
                if (running) Log.w("DroneLink", "recv err: $e")
            }
        }
    }

    var onPacket: ((ByteArray) -> Unit)? = null
    var onProgress: ((Int, Int) -> Unit)? = null

    fun open() {
        if (socket != null) return
        socket = DatagramSocket()
        socket?.soTimeout = 1000
        running = true
        thread.start()
    }

    fun close() {
        running = false
        socket?.close()
        socket = null
    }

    fun sendRaw(data: ByteArray) {
        if (socket == null) open()
        val addr = InetAddress.getByName(host)
        val pkt = DatagramPacket(data, data.size, addr, port)
        socket?.send(pkt)
    }

    fun sendWaypoints(points: List<Pair<Double, Double>>, altitude: Int, speed: Double, photo: Boolean = true) {
        val batchSize = 31
        var idx = 0
        val total = points.size
        while (idx < total) {
            val end = minOf(idx + batchSize, total)
            val batch = points.subList(idx, end)
            val body = DroneProtocol.waypointBatch(batch, idx, altitude, speed)
            sendRaw(DroneProtocol.frame(body, 2))
            Thread.sleep(20)
            if (photo) {
                for (p in batch) {
                    sendPhoto()
                    Thread.sleep(300)
                }
            }
            idx = end
            onProgress?.invoke(idx, total)
        }
    }

    fun sendPhoto() {
        val body = DroneProtocol.cameraCommand(DroneProtocol.CMD_IMG_RC_CAPTURE)
        val pkt = DroneProtocol.frame(body)
        try {
            val sock = java.net.Socket(host, DroneProtocol.TCP_PORT)
            sock.getOutputStream().write(pkt)
            sock.getOutputStream().flush()
            sock.close()
        } catch (e: Exception) {
            Log.e("DroneLink", "photo err: $e")
        }
    }
}
