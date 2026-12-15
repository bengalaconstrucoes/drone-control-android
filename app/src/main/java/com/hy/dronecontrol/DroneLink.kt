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
                Logger.log("UDP", "recv ${data.size} bytes")
                Logger.hex("UDP", data)
                onPacket?.invoke(data)
            } catch (e: Exception) {
                if (running) {
                    if (e !is java.net.SocketTimeoutException) Logger.log("UDP", "recv err: $e")
                }
            }
        }
    }

    var onPacket: ((ByteArray) -> Unit)? = null
    var onProgress: ((Int, Int) -> Unit)? = null

    fun open() {
        if (socket != null) return
        try {
            val s = DatagramSocket(null)
            s.reuseAddress = true
            s.bind(java.net.InetSocketAddress(9961))
            socket = s
        } catch (e: Exception) {
            Logger.log("UDP", "bind 9961 err: $e; fallback")
            socket = DatagramSocket()
        }
        socket?.soTimeout = 1000
        running = true
        thread.start()
        // register app UDP with drone (off main thread)
        Thread {
            try {
                Thread.sleep(200)
                val body = DroneProtocol.cameraCommand(DroneProtocol.CMD_BIND_APP_UDP)
                sendRaw(DroneProtocol.frame(body, 0, false))
                Logger.log("UDP", "bind app sent")
            } catch (e: Exception) {
                Logger.log("UDP", "bind app err: $e")
            }
        }.start()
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
        Logger.log("UDP", "send ${data.size} bytes")
        Logger.hex("UDP", data)
    }

    fun sendWaypoints(points: List<Pair<Double, Double>>, altitude: Int, speed: Double, photo: Boolean = true) {
        val total = points.size
        for (idx in points.indices) {
            val p = points[idx]
            val body = DroneProtocol.waypointBody(p.first, p.second, idx % DroneProtocol.MAX_WAYPOINTS, altitude, speed)
            sendRaw(DroneProtocol.frame(body, 0, false))
            Thread.sleep(20)
            if (photo) {
                sendPhoto()
                Thread.sleep(300)
            }
            onProgress?.invoke(idx + 1, total)
        }
    }

    fun sendPhoto() {
        Thread {
            val body = DroneProtocol.cameraCommand(DroneProtocol.CMD_IMG_RC_CAPTURE)
            val pkt = DroneProtocol.frame(body)
            try {
                val sock = java.net.Socket(host, DroneProtocol.TCP_PORT)
                sock.getOutputStream().write(pkt)
                sock.getOutputStream().flush()
                sock.close()
                Logger.log("TCP", "photo sent")
            } catch (e: Exception) {
                Log.e("DroneLink", "photo err: $e")
                Logger.log("TCP", "photo err: $e")
            }
        }.start()
    }

    fun startVideo() {
        Thread {
            val body = DroneProtocol.cameraCommand(DroneProtocol.CMD_VID_RC_START)
            val pkt = DroneProtocol.frame(body)
            try {
                val sock = java.net.Socket(host, DroneProtocol.TCP_PORT)
                sock.getOutputStream().write(pkt)
                sock.getOutputStream().flush()
                sock.close()
                Logger.log("TCP", "video start sent")
            } catch (e: Exception) {
                Log.e("DroneLink", "video start err: $e")
                Logger.log("TCP", "video start err: $e")
            }
        }.start()
    }

    fun stopVideo() {
        Thread {
            val body = DroneProtocol.cameraCommand(DroneProtocol.CMD_VID_RC_STOP)
            val pkt = DroneProtocol.frame(body)
            try {
                val sock = java.net.Socket(host, DroneProtocol.TCP_PORT)
                sock.getOutputStream().write(pkt)
                sock.getOutputStream().flush()
                sock.close()
                Logger.log("TCP", "video stop sent")
            } catch (e: Exception) {
                Log.e("DroneLink", "video stop err: $e")
                Logger.log("TCP", "video stop err: $e")
            }
        }.start()
    }
}
