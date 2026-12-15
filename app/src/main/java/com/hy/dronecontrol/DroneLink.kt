package com.hy.dronecontrol

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import org.libsdl.app.SDLActivity
import org.libsdl.app.FlySendInfo

class DroneLink {
    @Volatile var onPacket: ((ByteArray) -> Unit)? = null
    @Volatile var onProgress: ((Int, Int) -> Unit)? = null
    @Volatile var onStatus: ((String) -> Unit)? = null
    @Volatile var isOpen: Boolean = false
        private set

    @Volatile private var socket: DatagramSocket? = null
    @Volatile private var recvThread: Thread? = null
    @Volatile private var watchdogThread: Thread? = null
    @Volatile private var lastPacketMs = 0L
    private val sendLock = Any()
    private val hexCount = ConcurrentHashMap<Int, Int>()

    @Synchronized
    fun open() {
        if (isOpen) return
        var s: DatagramSocket? = null
        try {
            s = DatagramSocket(null)
            s.reuseAddress = true
            s.bind(InetSocketAddress(9961))
        } catch (e: Exception) {
            Logger.log("UDP", "bind 9961 falhou: $e")
            onStatus?.invoke("Erro: bind 9961 falhou")
            try { s?.close() } catch (_: Exception) { }
            s = null
            return
        }
        val ds = s ?: return
        ds.soTimeout = 1000
        socket = ds
        isOpen = true
        lastPacketMs = 0L
        recvThread = Thread({ receiveLoop(ds) }, "udp-rx").apply {
            isDaemon = true
            start()
        }
        watchdogThread = Thread({
            while (isOpen) {
                try { Thread.sleep(5000) } catch (_: InterruptedException) { break }
                if (!isOpen) break
                val lp = lastPacketMs
                if (lp > 0 && System.currentTimeMillis() - lp > 12000) {
                    onStatus?.invoke("Sem sinal do drone")
                }
            }
        }, "udp-watchdog").apply {
            isDaemon = true
            start()
        }
        val localPort = ds.localPort
        onStatus?.invoke("Conectado (UDP $localPort)")
        Thread({
            try {
                Thread.sleep(200)
                if (isOpen) {
                    sendRaw(DroneProtocol.frame(DroneProtocol.cameraCommand(DroneProtocol.CMD_BIND_APP_UDP)))
                    Logger.log("UDP", "bind app enviado (porta local $localPort)")
                }
            } catch (e: Exception) {
                Logger.log("UDP", "bind app err: $e")
            }
        }, "udp-bind").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    fun close() {
        if (!isOpen && socket == null) return
        isOpen = false
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
        try {
            recvThread?.join(1000)
        } catch (_: InterruptedException) {
        }
        recvThread = null
        try {
            watchdogThread?.join(1000)
        } catch (_: InterruptedException) {
        }
        watchdogThread = null
        lastPacketMs = 0L
        onStatus?.invoke("Desconectado")
    }

    private fun receiveLoop(s: DatagramSocket) {
        val buf = ByteArray(4096)
        while (isOpen && !s.isClosed) {
            try {
                val pkt = DatagramPacket(buf, buf.size)
                s.receive(pkt)
                val data = buf.copyOf(pkt.length)
                lastPacketMs = System.currentTimeMillis()
                logPacket(data)
                onPacket?.invoke(data)
            } catch (e: java.net.SocketTimeoutException) {
                // timeout normal
            } catch (e: Exception) {
                if (isOpen) Logger.log("UDP", "recv err: $e")
                try { s.close() } catch (_: Exception) { }
                break
            }
        }
        if (isOpen) {
            isOpen = false
            onStatus?.invoke("Desconectado")
        }
    }

    private fun logPacket(data: ByteArray) {
        val type = if (data.size > 1) data[1].toInt() and 0xFF else -1
        val n = hexCount.merge(type, 1, Int::plus) ?: 1
        if (n <= 3) {
            Logger.log("UDP", "recv ${data.size} bytes type=$type ${Logger.hexString(data)}")
        } else if (n % 500 == 0) {
            Logger.log("UDP", "recv type=$type total=$n")
        }
    }

    fun sendRaw(data: ByteArray) {
        synchronized(sendLock) {
            if (!isOpen || socket == null) return
            val s = socket ?: return
            try {
                val pkt = DatagramPacket(
                    data, data.size,
                    InetAddress.getByName(DroneProtocol.DRONE_IP), DroneProtocol.UDP_PORT
                )
                s.send(pkt)
                if (data.size > 4 && (data[0].toInt() and 0xFF) == 0x48) {
                    Logger.log("UDP", "send ${data.size} bytes ${Logger.hexString(data)}")
                }
            } catch (e: Exception) {
                Logger.log("UDP", "send err: $e")
            }
        }
    }

    // Envia waypoints um por vez, com pausa entre eles. Retorna quantos foram enviados.
    fun sendWaypoints(points: List<MissionPlanner.Waypoint>, delayMs: Long = 20): Int {
        if (!isOpen) open()
        val total = points.size
        var sent = 0
        for ((idx, p) in points.withIndex()) {
            if (!isOpen) break
            val body = DroneProtocol.waypointBody(
                p.lat, p.lon, idx % DroneProtocol.MAX_WAYPOINTS,
                p.alt.toInt(), p.speed
            )
            sendRaw(DroneProtocol.frame(body, 0, false))
            if (!isOpen) break
            sent++
            onProgress?.invoke(sent, total)
            if (idx < total - 1) {
                try {
                    Thread.sleep(delayMs)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
        return sent
    }

    @Volatile private var cameraBusy = false

    private fun sendCameraCommand(cmd: Int, name: String) {
        if (cameraBusy) {
            Logger.log("TCP", "$name ignorado: comando de camera em andamento")
            return
        }
        cameraBusy = true
        Thread({
            var sock: Socket? = null
            try {
                sock = Socket()
                sock.connect(InetSocketAddress(DroneProtocol.DRONE_IP, DroneProtocol.TCP_PORT), 3000)
                sock.soTimeout = 3000
                val pkt = DroneProtocol.frame(DroneProtocol.cameraCommand(cmd))
                sock.getOutputStream().write(pkt)
                sock.getOutputStream().flush()
                Logger.log("TCP", "$name enviado")
            } catch (e: Exception) {
                Logger.log("TCP", "$name err: $e")
            } finally {
                try {
                    sock?.close()
                } catch (_: Exception) {
                }
                cameraBusy = false
            }
        }, "tcp-$cmd").apply {
            isDaemon = true
            start()
        }
    }

    fun sendRTH() {
        if (!isOpen) open()
        Thread {
            try {
                val info = FlySendInfo()
                info.GoHome = 1
                val sdl = SDLActivity()
                val data = sdl.nativeGetFlySendData2(info, 0)
                if (data != null) {
                    sendRaw(data)
                    Logger.log("RTH", "pacote RTH enviado (${data.size} bytes)")
                    onStatus?.invoke("RTH enviado")
                } else {
                    Logger.log("RTH", "native retornou null")
                    onStatus?.invoke("RTH falhou (null)")
                }
            } catch (e: Throwable) {
                Logger.log("RTH", "err: $e")
                onStatus?.invoke("RTH falhou: ${e.message}")
            }
        }.start()
    }

    fun sendPhoto() = sendCameraCommand(DroneProtocol.CMD_IMG_RC_CAPTURE, "foto")
    fun startVideo() = sendCameraCommand(DroneProtocol.CMD_VID_RC_START, "video inicio")
    fun stopVideo() = sendCameraCommand(DroneProtocol.CMD_VID_RC_STOP, "video parada")
}
